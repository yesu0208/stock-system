package arile.toy.stocksystem.stockserver.market.phase;

import arile.toy.stocksystem.stockserver.common.cache.ResponseCacheRebuilder;
import arile.toy.stocksystem.stockserver.common.time.MarketDay;
import arile.toy.stocksystem.stockserver.external.stock.checker.MarketTimeChecker;
import arile.toy.stocksystem.stockserver.external.stock.manager.ExternalStockProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.mockito.BDDMockito.*;

/** 장 전 정리 Job */
@DisplayName("[Job] 장 전 정리 Job 테스트")
@ExtendWith(MockitoExtension.class)
class PreOpenCleanupJobTest {

    private static final List<String> STOCK_CODES = List.of("005930");
    // 2026-12-24 08:40 KST = 2026-12-23T23:40Z
    private static final Instant NOW = Instant.parse("2026-12-23T23:40:00Z");

    @InjectMocks private PreOpenCleanupJob sut;

    @Mock private MarketCloseCleanupService marketCloseCleanupService;
    @Mock private ExternalStockProperties externalStockProperties;
    @Mock private MarketTimeChecker marketTimeChecker;
    @Mock private StringRedisTemplate redisTemplate;
    @Mock private ValueOperations<String, String> valueOps;
    @Mock private ResponseCacheRebuilder responseCacheRebuilder;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(sut, "serverGroup", "A");
        sut.clock = Clock.fixed(NOW, ZoneOffset.UTC);
    }

    @DisplayName("오늘 0시(KST) 이전에 접수돼 남은 항목을 정리한다 (그룹·날짜별 하루 한 번)")
    @Test
    void givenWeekday_whenRunning_thenCleansUpStaleItemsOnce() {
        given(marketTimeChecker.isTodayHoliday()).willReturn(false);
        given(externalStockProperties.getOpen()).willReturn(STOCK_CODES);
        given(redisTemplate.opsForValue()).willReturn(valueOps);
        given(valueOps.setIfAbsent("pre-open-cleanup:A:2026-12-24", "DONE", Duration.ofHours(12))).willReturn(true);

        sut.runPreOpenCleanup();

        // 2026-12-24 00:00 KST = 2026-12-23T15:00Z
        then(marketCloseCleanupService).should().cleanUpStale(STOCK_CODES, Instant.parse("2026-12-23T15:00:00Z"));
        then(responseCacheRebuilder).should().rebuild(STOCK_CODES);
        org.assertj.core.api.Assertions.assertThat(MarketDay.startOfToday(sut.clock))
                .isEqualTo(Instant.parse("2026-12-23T15:00:00Z"));
    }

    @DisplayName("오늘 이미 실행했으면(다른 인스턴스 포함) 다시 정리하지 않는다")
    @Test
    void givenAlreadyRan_whenRunning_thenSkips() {
        given(marketTimeChecker.isTodayHoliday()).willReturn(false);
        given(externalStockProperties.getOpen()).willReturn(STOCK_CODES);
        given(redisTemplate.opsForValue()).willReturn(valueOps);
        given(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).willReturn(false);

        sut.runPreOpenCleanup();

        then(marketCloseCleanupService).shouldHaveNoInteractions();
    }

    @DisplayName("휴장일이면 아무것도 하지 않는다")
    @Test
    void givenHoliday_whenRunning_thenSkips() {
        given(marketTimeChecker.isTodayHoliday()).willReturn(true);

        sut.runPreOpenCleanup();

        then(marketCloseCleanupService).shouldHaveNoInteractions();
        then(redisTemplate).shouldHaveNoInteractions();
    }
}
