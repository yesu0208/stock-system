package arile.toy.stocksystem.stockserver.external.stock.executor;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 종목별 단일 실행기 */
@DisplayName("[Executor] 종목별 단일 실행기 테스트")
class StockTickExecutorTest {

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private StockTickExecutor sut;

    @AfterEach
    void tearDown() {
        if (sut != null) {
            sut.shutdown();
        }
    }

    /** laneOf 결과가 서로 다른 두 종목 코드 */
    private String[] codesOnDifferentLanes() {
        String first = "005930";
        for (int i = 0; i < 1000; i++) {
            String candidate = String.format("%06d", i);
            if (sut.laneOf(candidate) != sut.laneOf(first)) {
                return new String[]{first, candidate};
            }
        }
        throw new IllegalStateException("no code on a different lane");
    }

    @Test
    @DisplayName("같은 종목의 작업은 넘긴 순서대로 하나씩 실행한다")
    void sameStock_inOrder() throws Exception {
        sut = new StockTickExecutor(4, 100, meterRegistry);
        List<Integer> seen = new CopyOnWriteArrayList<>();
        CountDownLatch done = new CountDownLatch(50);

        for (int i = 0; i < 50; i++) {
            int n = i;
            sut.execute("005930", () -> {
                seen.add(n);
                done.countDown();
            });
        }

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(seen).containsExactlyElementsOf(IntStream.range(0, 50).boxed().toList());
    }

    @Test
    @DisplayName("한 종목이 오래 걸려도 다른 레인의 종목은 기다리지 않는다")
    void slowStock_doesNotBlockOthers() throws Exception {
        sut = new StockTickExecutor(4, 100, meterRegistry);
        String[] codes = codesOnDifferentLanes();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch otherDone = new CountDownLatch(1);

        sut.execute(codes[0], () -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        sut.execute(codes[1], otherDone::countDown);

        assertThat(otherDone.await(2, TimeUnit.SECONDS)).isTrue();
        release.countDown();
    }

    @Test
    @DisplayName("작업이 예외를 던져도 레인은 계속 다음 작업을 처리한다")
    void failingTask_laneContinues() throws Exception {
        sut = new StockTickExecutor(1, 100, meterRegistry);
        CountDownLatch done = new CountDownLatch(1);

        sut.execute("005930", () -> {
            throw new IllegalStateException("boom");
        });
        sut.execute("005930", done::countDown);

        assertThat(done.await(2, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    @DisplayName("대기열이 가득 차면 버리지 않고 자리가 날 때까지 기다렸다가 넣는다 (역압력)")
    void fullQueue_waitsForSpace() throws Exception {
        sut = new StockTickExecutor(1, 1, meterRegistry);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        List<Integer> seen = new CopyOnWriteArrayList<>();
        CountDownLatch allDone = new CountDownLatch(3);

        sut.execute("005930", () -> {            // 실행 중 (레인 점유)
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            seen.add(1);
            allDone.countDown();
        });
        assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
        sut.execute("005930", () -> { seen.add(2); allDone.countDown(); });   // 대기열 1칸 차지

        AtomicBoolean thirdSubmitted = new AtomicBoolean(false);
        Thread submitter = new Thread(() -> {
            sut.execute("005930", () -> { seen.add(3); allDone.countDown(); });   // 가득 참 → 기다림
            thirdSubmitted.set(true);
        });
        submitter.start();
        Thread.sleep(200);
        assertThat(thirdSubmitted).isFalse();

        release.countDown();
        submitter.join(2000);

        assertThat(thirdSubmitted).isTrue();
        assertThat(allDone.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(seen).containsExactly(1, 2, 3);
        assertThat(meterRegistry.counter("tick.executor.backpressure").count()).isGreaterThanOrEqualTo(1.0);
    }

    @Test
    @DisplayName("레인 수는 1 이상이어야 하고, 종료 후에는 작업을 받지 않는다")
    void validationAndShutdown() {
        assertThatThrownBy(() -> new StockTickExecutor(0, 10, meterRegistry))
                .isInstanceOf(IllegalArgumentException.class);

        sut = new StockTickExecutor(2, 10, meterRegistry);
        assertThat(sut.laneCount()).isEqualTo(2);
        sut.shutdown();
        assertThatThrownBy(() -> sut.execute("005930", () -> { }))
                .isInstanceOf(RejectedExecutionException.class);
        sut = null;
    }
}
