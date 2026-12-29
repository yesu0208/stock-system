package arile.toy.stocksystem.stockserver.external.stock.executor;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 종목별 단일 실행기
 *
 * 시세 WebSocket 스레드 하나가 전 종목의 저장·발행·자동주문·트레일링·OTOCO·매칭·알림·캔들을 차례로 처리하면
 * 한 종목의 DB·HTTP 지연이 전 종목을 멈추므로, 종목 코드 해시로 N개의 단일 스레드 실행기(레인) 중 하나에 넘김
 *  - 같은 종목은 항상 같은 레인 → 틱 순서 유지, 한 종목의 체결 처리는 한 스레드에서만(단일 기록자)
 *  - 다른 레인의 종목은 서로 기다리지 않음
 *  - 레인 대기열이 가득 차면 WebSocket 스레드가 자리가 날 때까지 기다림(역압력) — 틱을 버리지 않고,
 *    호출 스레드에서 직접 실행하지도 않음(같은 종목이 두 스레드에서 동시에 처리되면 순서가 깨짐)
 * 실행기는 빈(Bean)으로 등록하지 않음 — Executor 빈이 생기면 Spring Boot 기본 applicationTaskExecutor 가 빠짐
 */
@Slf4j
@Component
public class StockTickExecutor {

    static final int DEFAULT_QUEUE_CAPACITY = 10_000;
    private static final long SHUTDOWN_WAIT_SECONDS = 5;

    private final ThreadPoolExecutor[] lanes;
    private final Counter backpressureCounter;

    @Autowired
    public StockTickExecutor(@Value("${stock.tick-executor.lanes:4}") int laneCount,
                             ObjectProvider<MeterRegistry> meterRegistry) {
        this(laneCount, DEFAULT_QUEUE_CAPACITY, meterRegistry.getIfAvailable(() -> Metrics.globalRegistry));
    }

    StockTickExecutor(int laneCount, int queueCapacity, MeterRegistry meterRegistry) {
        if (laneCount < 1) {
            throw new IllegalArgumentException("laneCount must be >= 1");
        }
        this.backpressureCounter = Counter.builder("tick.executor.backpressure")
                .description("레인 대기열이 가득 차서 시세 수신 스레드가 기다린 횟수")
                .register(meterRegistry);
        this.lanes = new ThreadPoolExecutor[laneCount];
        for (int i = 0; i < laneCount; i++) {
            ThreadPoolExecutor lane = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(queueCapacity),
                    Thread.ofPlatform().name("stock-tick-" + i + "-", 0).daemon(true).factory(),
                    this::waitForSpace);
            lanes[i] = lane;
            Gauge.builder("tick.executor.queue.size", lane, l -> l.getQueue().size())
                    .tag("lane", String.valueOf(i))
                    .register(meterRegistry);
        }
    }

    /** 이 종목의 레인에서 작업 실행 (같은 종목의 작업은 넘긴 순서대로 하나씩) */
    public void execute(String stockCode, Runnable task) {
        lanes[laneOf(stockCode)].execute(() -> {
            try {
                task.run();
            } catch (Exception e) {
                log.error("Stock tick task failed. stockCode={}", stockCode, e);
            }
        });
    }

    int laneOf(String stockCode) {
        return Math.floorMod(stockCode == null ? 0 : stockCode.hashCode(), lanes.length);
    }

    int laneCount() {
        return lanes.length;
    }

    /** 대기열이 가득 차면 자리가 날 때까지 기다림 (종료 중이면 거절) */
    private void waitForSpace(Runnable task, ThreadPoolExecutor lane) {
        if (lane.isShutdown()) {
            throw new RejectedExecutionException("Stock tick executor is shut down");
        }
        backpressureCounter.increment();
        try {
            lane.getQueue().put(task);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RejectedExecutionException("Interrupted while waiting for tick lane", e);
        }
    }

    @PreDestroy
    public void shutdown() {
        for (ThreadPoolExecutor lane : lanes) {
            lane.shutdown();
        }
        for (ThreadPoolExecutor lane : lanes) {
            try {
                if (!lane.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                    lane.shutdownNow();
                }
            } catch (InterruptedException e) {
                lane.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }
}
