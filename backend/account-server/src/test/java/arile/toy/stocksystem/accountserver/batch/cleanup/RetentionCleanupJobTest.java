package arile.toy.stocksystem.accountserver.batch.cleanup;

import arile.toy.stocksystem.accountserver.trade.entity.AppliedTradeEntity;
import arile.toy.stocksystem.accountserver.trade.repository.AppliedTradeRepository;
import arile.toy.stocksystem.accountserver.useraccount.entity.ProcessedRequestEntity;
import arile.toy.stocksystem.accountserver.useraccount.repository.ProcessedRequestRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@ActiveProfiles("test")
@DisplayName("[Job] 멱등 기록 정리 테스트")
class RetentionCleanupJobTest {

    private static final Instant OLD = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant RECENT = Instant.parse("2026-12-20T00:00:00Z");

    @Autowired private AppliedTradeRepository appliedTradeRepository;
    @Autowired private ProcessedRequestRepository processedRequestRepository;

    private RetentionCleanupJob job() {
        RetentionCleanupJob job = new RetentionCleanupJob(appliedTradeRepository, processedRequestRepository, 30);
        job.clock = Clock.fixed(Instant.parse("2026-12-24T18:20:00Z"), ZoneOffset.UTC);
        return job;
    }

    private void saveProcessed(String requestId, Instant processedAt) {
        ProcessedRequestEntity entity = ProcessedRequestEntity.of(requestId, true);
        ReflectionTestUtils.setField(entity, "processedAt", processedAt);
        processedRequestRepository.saveAndFlush(entity);
    }

    @Test
    @DisplayName("보관 기간(30일)이 지난 체결 반영 기록만 지운다 (JPQL 이 실제 DB 에서 동작)")
    void appliedTrades() {
        AppliedTradeEntity old = AppliedTradeEntity.of("005930", 1L);
        AppliedTradeEntity recent = AppliedTradeEntity.of("005930", 2L);
        ReflectionTestUtils.setField(old, "appliedAt", OLD);
        ReflectionTestUtils.setField(recent, "appliedAt", RECENT);
        appliedTradeRepository.saveAndFlush(old);
        appliedTradeRepository.saveAndFlush(recent);

        job().cleanUp();

        assertThat(appliedTradeRepository.existsByStockCodeAndTradeId("005930", 1L)).isFalse();
        assertThat(appliedTradeRepository.existsByStockCodeAndTradeId("005930", 2L)).isTrue();
    }

    @Test
    @DisplayName("요청 결과는 30일이 지나면 지우되, 기업 행위 기록(corporate:)은 오래돼도 남긴다")
    void processedRequests() {
        saveProcessed("reserve:old", OLD);
        saveProcessed("reserve:recent", RECENT);
        saveProcessed("corporate:005930-split-2026", OLD);

        job().cleanUp();

        assertThat(processedRequestRepository.existsById("reserve:old")).isFalse();
        assertThat(processedRequestRepository.existsById("reserve:recent")).isTrue();
        assertThat(processedRequestRepository.existsById("corporate:005930-split-2026")).isTrue();
    }
}
