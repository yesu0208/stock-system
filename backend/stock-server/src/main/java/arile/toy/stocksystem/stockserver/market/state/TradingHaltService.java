package arile.toy.stocksystem.stockserver.market.state;

import arile.toy.stocksystem.stockserver.external.stock.manager.ExternalStockProperties;
import arile.toy.stocksystem.stockserver.market.phase.StockServerMarketPhase;
import arile.toy.stocksystem.stockserver.market.phase.StockServerMarketPhaseRegistry;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * 신규 주문 차단 판단 (거래 중단·긴급 차단)
 *  1) 관리자 긴급 차단: Redis trading:halt:all(전체) / trading:halt:{종목}(종목) — bff 관리자 API 로 켜고 끔
 *  2) 거래소 거래정지: 체결 틱의 TRHT_YN = 'Y'
 *  3) 시세 수신 멈춤: 정규장·애프터마켓 중인데 이 서버가 맡은 종목 전체에서 N초(기본 60초) 동안 체결·호가 틱이 모두 없음
 *     → 시세가 끊긴 채 주문을 받으면 체결되지 않는 주문만 쌓이므로 신규 주문을 막음 (취소는 허용)
 *     동시호가 중에는 체결 틱이 없고 애프터마켓은 체결이 뜸하므로 호가 틱까지 봄
 *     한 종목만 조용한 것은 정상(거래 적은 종목)이라 종목별로는 판단하지 않음
 */
@Slf4j
@Service
public class TradingHaltService {

    public static final String HALT_ALL_KEY = "trading:halt:all";
    public static final String HALT_STOCK_PREFIX = "trading:halt:";

    /** 차단 사유 */
    public enum HaltReason {
        MANUAL_ALL, MANUAL_STOCK, EXCHANGE_HALT, FEED_STALE
    }

    private final StringRedisTemplate redisTemplate;
    private final StockTradingState stockTradingState;
    private final StockServerMarketPhaseRegistry phaseRegistry;
    private final ExternalStockProperties stockProperties;
    private final long feedStaleMillis;

    private volatile boolean feedStale;

    public TradingHaltService(StringRedisTemplate redisTemplate,
                              StockTradingState stockTradingState,
                              StockServerMarketPhaseRegistry phaseRegistry,
                              ExternalStockProperties stockProperties,
                              @Value("${trading-halt.feed-stale-seconds:60}") long feedStaleSeconds,
                              ObjectProvider<MeterRegistry> meterRegistry) {
        this.redisTemplate = redisTemplate;
        this.stockTradingState = stockTradingState;
        this.phaseRegistry = phaseRegistry;
        this.stockProperties = stockProperties;
        this.feedStaleMillis = feedStaleSeconds * 1000;
        Gauge.builder("trading.halt.feed_stale", this, s -> s.feedStale ? 1 : 0)
                .description("시세 수신 멈춤으로 신규 주문을 막는 중이면 1")
                .register(meterRegistry.getIfAvailable(() -> Metrics.globalRegistry));
    }

    /** 이 종목의 신규 주문을 막아야 하면 사유 */
    public Optional<HaltReason> haltReason(String stockCode) {
        Optional<HaltReason> manual = manualHalt(stockCode);
        if (manual.isPresent()) {
            return manual;
        }
        if (stockTradingState.isExchangeHalted(stockCode)) {
            return Optional.of(HaltReason.EXCHANGE_HALT);
        }
        if (feedStale && isTradingSession(phaseRegistry.getPhase(stockCode))) {
            return Optional.of(HaltReason.FEED_STALE);
        }
        return Optional.empty();
    }

    /** 5초마다 시세 수신 멈춤 확인 (정규장·애프터마켓 종목이 하나라도 있을 때만) */
    @Scheduled(fixedDelay = 5_000L, initialDelay = 30_000L)
    public void checkFeed() {
        boolean anyOpen = stockProperties.getOpen().stream()
                .anyMatch(code -> isTradingSession(phaseRegistry.getPhase(code)));
        boolean stale = anyOpen && stockTradingState.millisSinceLastTick() > feedStaleMillis;
        if (stale && !feedStale) {
            log.error("Market data feed stale: no tick for {}s during the trading session. Blocking new orders.",
                    feedStaleMillis / 1000);
        } else if (!stale && feedStale) {
            log.warn("Market data feed recovered. Accepting new orders again.");
        }
        feedStale = stale;
    }

    private static boolean isTradingSession(StockServerMarketPhase phase) {
        return phase == StockServerMarketPhase.OPEN || phase == StockServerMarketPhase.AFTER;
    }

    boolean isFeedStale() {
        return feedStale;
    }

    private Optional<HaltReason> manualHalt(String stockCode) {
        try {
            List<String> values = redisTemplate.opsForValue().multiGet(Arrays.asList(HALT_ALL_KEY, HALT_STOCK_PREFIX + stockCode));
            if (values == null) {
                return Optional.empty();
            }
            if (values.size() > 0 && isOn(values.get(0))) {
                return Optional.of(HaltReason.MANUAL_ALL);
            }
            if (values.size() > 1 && isOn(values.get(1))) {
                return Optional.of(HaltReason.MANUAL_STOCK);
            }
            return Optional.empty();
        } catch (DataAccessException e) {
            // Redis 장애: 차단 스위치를 못 읽음 → 막지 않음 (Redis 가 없으면 주문 처리 자체가 어차피 실패)
            log.warn("Failed to read trading halt switch. stockCode={}", stockCode, e);
            return Optional.empty();
        }
    }

    private static boolean isOn(String value) {
        return value != null && !value.isBlank() && !"0".equals(value) && !"false".equalsIgnoreCase(value);
    }
}
