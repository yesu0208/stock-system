package arile.toy.stocksystem.accountserver.batch.service;

import arile.toy.stocksystem.accountserver.batch.entity.BatchRunEntity;
import arile.toy.stocksystem.accountserver.batch.entity.BatchStatus;
import arile.toy.stocksystem.accountserver.batch.entity.BatchStep;
import arile.toy.stocksystem.accountserver.batch.repository.BatchRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@ActiveProfiles("test")
@Import(BatchRunService.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)   // 서비스가 REQUIRES_NEW 로 커밋 → 테스트 트랜잭션 없이 매번 비우고 시작
@DisplayName("[Batch] 장 마감 뒤 배치 순서 기록 테스트")
class BatchRunServiceTest {

    @Autowired private BatchRunService sut;
    @Autowired private BatchRunRepository repository;

    private static final LocalDate DAY = LocalDate.of(2026, 12, 24);

    /** @Transactional 프록시가 아니라 실제 객체의 시계를 바꿈 */
    private BatchRunService target() {
        return AopTestUtils.getTargetObject(sut);
    }

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        target().clock = Clock.fixed(Instant.parse("2026-12-24T11:10:00Z"), ZoneOffset.UTC);   // 한국 20:10
    }

    @Test
    @DisplayName("오늘(한국 날짜)과 마지막 시도 시각(23:55) 판단")
    void todayAndLastAttempt() {
        assertThat(sut.today()).isEqualTo(DAY);
        assertThat(sut.isLastAttempt()).isFalse();

        target().clock = Clock.fixed(Instant.parse("2026-12-24T14:55:00Z"), ZoneOffset.UTC);   // 한국 23:55
        assertThat(sut.isLastAttempt()).isTrue();
    }

    @Test
    @DisplayName("앞 단계가 끝나야 다음 단계를 실행하고, 끝난 단계는 다시 실행하지 않는다")
    void ordering() {
        assertThat(sut.shouldRun(DAY, BatchStep.LEVERAGE, BatchStep.SETTLE)).isFalse();   // 정산 전

        sut.markDone(DAY, BatchStep.SETTLE);
        assertThat(sut.shouldRun(DAY, BatchStep.LEVERAGE, BatchStep.SETTLE)).isTrue();
        assertThat(sut.shouldRun(DAY, BatchStep.RANK, BatchStep.LEVERAGE)).isFalse();

        sut.markRunning(DAY, BatchStep.LEVERAGE);
        sut.markDone(DAY, BatchStep.LEVERAGE);
        assertThat(sut.shouldRun(DAY, BatchStep.LEVERAGE, BatchStep.SETTLE)).isFalse();   // 이미 완료
        assertThat(sut.shouldRun(DAY, BatchStep.RANK, BatchStep.LEVERAGE)).isTrue();

        assertThat(sut.isDone(DAY.plusDays(1), BatchStep.SETTLE)).isFalse();              // 날짜별
    }

    @Test
    @DisplayName("실패하면 FAILED 로 남고 다음 시도에서 다시 실행 대상이 된다 (한 날짜·단계에 한 줄)")
    void failedThenRetried() {
        sut.markDone(DAY, BatchStep.SETTLE);
        sut.markRunning(DAY, BatchStep.LEVERAGE);
        sut.markFailed(DAY, BatchStep.LEVERAGE, "x".repeat(600));

        BatchRunEntity failed = repository.findByRunDateAndStep(DAY, BatchStep.LEVERAGE).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(failed.getMessage()).hasSize(500);
        assertThat(sut.shouldRun(DAY, BatchStep.LEVERAGE, BatchStep.SETTLE)).isTrue();

        sut.markRunning(DAY, BatchStep.LEVERAGE);
        sut.markDone(DAY, BatchStep.LEVERAGE);
        assertThat(repository.findAll()).hasSize(2);
        assertThat(repository.findByRunDateAndStep(DAY, BatchStep.LEVERAGE).orElseThrow().getMessage()).isNull();
    }

    @Test
    @DisplayName("거래일 20:00 이후 오늘 정산이 끝나기 전까지만 정산 대기로 본다 (휴장일·20:00 전은 대기 아님)")
    void waitingForSettle() {
        target().clock = Clock.fixed(Instant.parse("2026-12-24T11:02:00Z"), ZoneOffset.UTC);   // 한국 20:02
        assertThat(sut.isWaitingForSettle(true)).isTrue();
        assertThat(sut.isWaitingForSettle(false)).isFalse();                                   // 휴장일

        target().clock = Clock.fixed(Instant.parse("2026-12-24T10:59:00Z"), ZoneOffset.UTC);   // 한국 19:59
        assertThat(sut.isWaitingForSettle(true)).isFalse();

        target().clock = Clock.fixed(Instant.parse("2026-12-24T11:02:00Z"), ZoneOffset.UTC);
        sut.markDone(DAY, BatchStep.SETTLE);
        assertThat(sut.isWaitingForSettle(true)).isFalse();                                    // 정산 끝남

        target().clock = Clock.fixed(Instant.parse("2026-12-24T23:30:00Z"), ZoneOffset.UTC);   // 다음 날 한국 08:30
        assertThat(sut.isWaitingForSettle(true)).isFalse();
    }
}
