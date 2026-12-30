package arile.toy.stocksystem.stockserver.market.state;

import arile.toy.stocksystem.stockserver.common.time.MarketDay;
import arile.toy.stocksystem.stockserver.external.stock.message.TradePriceTickMessage;
import arile.toy.stocksystem.stockserver.external.stock.parser.TradePriceTickParser.TickMeta;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 종목별 거래 상태 — 체결 틱·호가 틱으로 갱신 (둘 다 그 종목의 레인에서 호출되어 도착 순서대로 처리)
 *
 * 실제 KIS 시세 관찰 (동시호가·단일가 중에는 체결 틱이 오지 않고 호가 틱의 시간 구분 코드만 바뀜)
 *  - 15:20 종가 동시호가: 호가 시간 구분 0 → A, 체결 틱 없음
 *  - 15:30 종가 단일가 체결: 종목마다 임의 종료(수 초 차이), 단일가 체결 틱과 호가 0 복귀의 도착 순서는 종목마다 다름
 *  - 15:40~16:00 장후 시간외 종가: 체결 틱 시간 구분 0·장운영 31
 *  - 16:00~20:00 애프터마켓: 정규장과 같은 접속매매 (시간 구분 0·장운영 20)
 *
 * 들고 있는 것
 *  - 단일가 대기: 호가 시간 구분이 0 에서 다른 값으로 바뀌면 켜지고, 그 뒤 처음 오는 보통 매매 체결 틱(= 단일가 체결)에서 꺼짐
 *    (애프터마켓 시작 때도 꺼짐)
 *  - 접속매매 확인: 최근 호가 시간 구분·최근 체결 틱 장운영 코드 (장 단계가 정규장·애프터로 바뀌면 지움 → 새 틱이 와야 다시 확인)
 *  - VI: 호가·체결 시간 구분 C 이면 표시, 호가가 다른 값으로 바뀌거나 단일가 체결 틱이 오면 해제
 *    (그 종목 틱이 5분 넘게 없으면 표시만 해제)
 *  - 거래소 거래정지(TRHT_YN), 기준가(체결 틱 → 호가 틱), 마지막 실제 체결가, 마지막 틱 시각
 * 화면 표시용으로 VI·거래정지 상태가 바뀔 때만 Redis 에 적어 둠 (bff 가 읽음, 틱마다 쓰지 않음)
 *  - trading:vi:{종목}            VI 진행 중 (5분 TTL, VI 가 이어지는 동안 1분마다 연장)
 *  - trading:exchange-halt:{종목}  거래소 거래정지 (1일 TTL)
 */
@Slf4j
@Component
public class StockTradingState {

    /** 체결 틱 한 건의 종류 */
    public enum TickKind {
        /** 접속매매 체결 (정규장·애프터마켓) */
        CONTINUOUS,
        /** 단일가 체결 (시가·종가·VI 해제) */
        AUCTION,
        /** 우리가 다루지 않는 매매 (장후 시간외 종가 등) 또는 예상 체결가 틱 */
        OTHER
    }

    static final long VI_MAX_MILLIS = 5 * 60 * 1000L;
    static final long QUOTE_FRESH_MILLIS = 5 * 60 * 1000L;
    static final long VI_MIRROR_REFRESH_MILLIS = 60 * 1000L;
    public static final String VI_KEY_PREFIX = "trading:vi:";
    public static final String EXCHANGE_HALT_KEY_PREFIX = "trading:exchange-halt:";
    private static final Duration VI_TTL = Duration.ofMillis(VI_MAX_MILLIS);
    private static final Duration EXCHANGE_HALT_TTL = Duration.ofDays(1);
    private static final DateTimeFormatter BASIC_DATE = DateTimeFormatter.BASIC_ISO_DATE;
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** 호가 틱으로 구한 기준가는 이 시각(한국) 이후에 받은 것만 그날 기준가로 인정 (호가 틱에는 영업일자가 없음) */
    static final LocalTime QUOTE_BASE_PRICE_FROM = LocalTime.of(8, 30);

    /** 기준가와 그 영업일 */
    public record BasePrice(LocalDate businessDate, int price) {
    }

    private final Map<String, BasePrice> tickBasePrices = new ConcurrentHashMap<>();
    private final Map<String, BasePrice> quoteBasePrices = new ConcurrentHashMap<>();
    private final Map<String, Boolean> exchangeHalted = new ConcurrentHashMap<>();
    private final Map<String, Long> viMirroredAt = new ConcurrentHashMap<>();
    private final Map<String, Boolean> auctionPending = new ConcurrentHashMap<>();
    private final Map<String, String> lastQuoteHourClass = new ConcurrentHashMap<>();
    private final Map<String, Long> lastQuoteMillis = new ConcurrentHashMap<>();
    private final Map<String, String> lastTradeOperation = new ConcurrentHashMap<>();
    private final Map<String, Long> lastStockTickMillis = new ConcurrentHashMap<>();
    private final Map<String, String> lastTradeStateLog = new ConcurrentHashMap<>();
    /** 마지막 실제 체결가 (예상가 틱·시간외 종가 제외) — 트레일링 스탑 기준가를 서버가 정할 때 */
    private final Map<String, Integer> lastTradePrices = new ConcurrentHashMap<>();
    private volatile long lastTickMillis;

    Clock clock = Clock.systemUTC();

    /** 상태 표시용 Redis (테스트에서는 없음) */
    private StringRedisTemplate redisTemplate;

    @Autowired(required = false)
    public void setRedisTemplate(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 체결 틱 한 건을 반영하고 그 틱의 종류를 돌려줌 (틱마다 정확히 한 번 호출)
     * 보통 매매(장운영 20) 틱 중 단일가 대기 중 처음 오는 틱, 또는 체결 구분 3(단일가)은 단일가 체결
     * 시간외 종가(31) 등 다른 매매의 틱은 단일가 대기를 소비하지 않음
     */
    public TickKind onTick(TradePriceTickMessage tick, TickMeta meta) {
        long now = clock.millis();
        String stockCode = tick.stockCode();
        lastTickMillis = now;
        lastStockTickMillis.put(stockCode, now);
        logTradeStateChange(stockCode, meta);

        Integer prevClose = tick.prevClosePrice();
        if (prevClose != null && prevClose > 0) {
            tickBasePrices.put(stockCode, new BasePrice(businessDate(meta), prevClose));
        }

        if (meta.tradingHalted()) {
            if (exchangeHalted.put(stockCode, true) == null) {
                mirror(EXCHANGE_HALT_KEY_PREFIX + stockCode, EXCHANGE_HALT_TTL);
            }
        } else if (exchangeHalted.remove(stockCode) != null) {
            mirror(EXCHANGE_HALT_KEY_PREFIX + stockCode, null);
        }

        if (meta.viActive() || meta.expectedPriceOnly()) {
            // 예상 체결가 틱: 실제 체결이 아님 → 단일가 대기만 켬
            auctionPending.put(stockCode, true);
            if (meta.viActive()) {
                markVi(stockCode, now);
            }
            return TickKind.OTHER;
        }

        lastTradeOperation.put(stockCode, meta.marketOperationCode());
        TickKind kind = TickKind.OTHER;
        if (meta.regularTrade()) {
            boolean auction = auctionPending.remove(stockCode) != null || "3".equals(tick.tradingType());
            if (auction) {
                clearVi(stockCode);
            }
            kind = auction ? TickKind.AUCTION : TickKind.CONTINUOUS;
        }

        if (kind != TickKind.OTHER && tick.curPrice() != null && tick.curPrice() > 0) {
            lastTradePrices.put(stockCode, tick.curPrice());
        }
        return kind;
    }

    /**
     * 호가 틱 한 건을 반영
     * 시간 구분이 0 에서 다른 값으로 바뀔 때만 단일가 대기를 켬:
     * 단일가 체결 틱이 호가보다 먼저 오면 그 뒤에 남은 동시호가 호가가 대기를 다시 켜지 않게
     * @param hourClassCode   호가의 시간 구분 (0 이 아니면 동시호가·단일가 진행 중)
     * @param quoteBasePrice  호가로 구한 기준가 (예상 체결가 − 예상 체결 전일 대비), 모르면 null
     */
    public void onQuote(String stockCode, String hourClassCode, Integer quoteBasePrice) {
        long now = clock.millis();
        lastTickMillis = now;
        lastStockTickMillis.put(stockCode, now);

        String code = hourClassCode == null || hourClassCode.isBlank() ? "0" : hourClassCode.trim();
        String before = lastQuoteHourClass.put(stockCode, code);
        lastQuoteMillis.put(stockCode, now);
        if (!code.equals(before)) {
            log.info("Quote state changed. stockCode={}, hourClassCode={} -> {}", stockCode, before, code);
        }

        if (!"0".equals(code) && !code.equals(before)) {
            auctionPending.put(stockCode, true);
        }
        // VI 는 시간 구분 C 인 동안만 (0 으로 돌아오거나 동시호가 A·B·D 로 넘어가면 해제, 단일가 대기는 유지)
        if ("C".equals(code)) {
            markVi(stockCode, now);
        } else {
            clearVi(stockCode);
        }

        if (quoteBasePrice != null && quoteBasePrice > 0) {
            ZonedDateTime kst = Instant.ofEpochMilli(now).atZone(KST);
            if (!kst.toLocalTime().isBefore(QUOTE_BASE_PRICE_FROM)) {
                quoteBasePrices.put(stockCode, new BasePrice(kst.toLocalDate(), quoteBasePrice));
            }
        }
    }

    /**
     * 정규장 시작: 접속매매 확인 값만 지움 → 이 단계에서 호가·체결 틱을 새로 받아야 즉시 체결
     * 단일가 대기·VI 와 마지막 호가 시간 구분은 유지 (9시 이후 오는 시가 단일가 체결 틱은 여전히 단일가)
     */
    public void resetContinuity(String stockCode) {
        lastQuoteMillis.remove(stockCode);
        lastTradeOperation.remove(stockCode);
    }

    /**
     * 애프터마켓 시작: 접속매매 확인 값과 함께 남은 단일가 대기·VI 도 지움
     * (애프터마켓은 처음부터 접속매매, 정규장의 단일가·VI 는 이어지지 않음)
     */
    public void resetForAfterMarket(String stockCode) {
        resetContinuity(stockCode);
        auctionPending.remove(stockCode);
        clearVi(stockCode);
    }

    /**
     * 지금 접속매매 중이라 최신 호가로 바로 체결해도 되는지
     * (장 단계가 정규장·애프터인지는 호출하는 쪽이 확인)
     *  - 이번 장 단계에서 받은 최근 호가의 시간 구분이 0, 그 호가가 5분 이내
     *  - 이번 장 단계에서 받은 최근 체결 틱이 보통 매매(장운영 20)
     *  - 단일가 체결을 기다리는 중이 아님
     */
    public boolean isContinuous(String stockCode) {
        if (auctionPending.containsKey(stockCode)) {
            return false;
        }
        Long quotedAt = lastQuoteMillis.get(stockCode);
        return "0".equals(lastQuoteHourClass.get(stockCode))
                && quotedAt != null && clock.millis() - quotedAt <= QUOTE_FRESH_MILLIS
                && "20".equals(lastTradeOperation.get(stockCode));
    }

    /** 단일가 체결을 기다리는 중 (동시호가·VI) */
    public boolean isAuctionPending(String stockCode) {
        return auctionPending.containsKey(stockCode);
    }

    /** 마지막 실제 체결가 (이 서버가 기동 후 받은 것) */
    public Optional<Integer> lastTradePrice(String stockCode) {
        return Optional.ofNullable(lastTradePrices.get(stockCode));
    }

    /** 오늘 기준가: 오늘 영업일의 체결 틱 → 오늘 받은 호가 틱 (둘 다 없으면 비어 있음) */
    public Optional<Integer> tickBasePrice(String stockCode, LocalDate today) {
        BasePrice fromTrade = tickBasePrices.get(stockCode);
        if (fromTrade != null && fromTrade.businessDate().equals(today)) {
            return Optional.of(fromTrade.price());
        }
        BasePrice fromQuote = quoteBasePrices.get(stockCode);
        if (fromQuote != null && fromQuote.businessDate().equals(today)) {
            return Optional.of(fromQuote.price());
        }
        return Optional.empty();
    }

    /** 거래소 거래정지(TRHT_YN) */
    public boolean isExchangeHalted(String stockCode) {
        return exchangeHalted.getOrDefault(stockCode, false);
    }

    /** VI 단일가 진행 중 (그 종목 틱이 5분 넘게 없으면 해제 신호를 놓친 것으로 보고 거짓) */
    public boolean isViActive(String stockCode) {
        if (!viMirroredAt.containsKey(stockCode)) {
            return false;
        }
        Long last = lastStockTickMillis.get(stockCode);
        return last != null && clock.millis() - last <= VI_MAX_MILLIS;
    }

    /** 마지막 틱(체결·호가) 이후 지난 시간(ms). 기동 후 한 번도 못 받았으면 Long.MAX_VALUE */
    public long millisSinceLastTick() {
        long last = lastTickMillis;
        return last == 0 ? Long.MAX_VALUE : clock.millis() - last;
    }

    private void markVi(String stockCode, long now) {
        Long mirrored = viMirroredAt.get(stockCode);
        if (mirrored == null || now - mirrored >= VI_MIRROR_REFRESH_MILLIS) {
            if (mirrored == null) {
                log.info("VI started. stockCode={}", stockCode);
            }
            viMirroredAt.put(stockCode, now);
            mirror(VI_KEY_PREFIX + stockCode, VI_TTL);
        }
    }

    private void clearVi(String stockCode) {
        if (viMirroredAt.remove(stockCode) != null) {
            log.info("VI ended. stockCode={}", stockCode);
            mirror(VI_KEY_PREFIX + stockCode, null);
        }
    }

    /** 체결 틱의 상태 코드(시간 구분·장운영·거래정지·마지막 필드)가 바뀔 때만 로그 */
    private void logTradeStateChange(String stockCode, TickMeta meta) {
        String state = meta.hourClassCode() + "/" + meta.marketOperationCode() + "/"
                + (meta.tradingHalted() ? "Y" : "N") + "/" + meta.sessionCode();
        String before = lastTradeStateLog.put(stockCode, state);
        if (!Objects.equals(before, state)) {
            log.info("Trade tick state changed. stockCode={}, hourClass/operation/halt/session={} -> {}",
                    stockCode, before, state);
        }
    }

    /** ttl 이 null 이면 삭제. 실패해도 틱 처리는 계속 (표시용) */
    private void mirror(String key, Duration ttl) {
        if (redisTemplate == null) {
            return;
        }
        try {
            if (ttl == null) {
                redisTemplate.delete(key);
            } else {
                redisTemplate.opsForValue().set(key, "1", ttl);
            }
        } catch (DataAccessException e) {
            log.warn("Trading status mirror failed. key={}", key, e);
        }
    }

    private LocalDate businessDate(TickMeta meta) {
        if (meta.businessDate() != null) {
            try {
                return LocalDate.parse(meta.businessDate(), BASIC_DATE);
            } catch (DateTimeParseException ignored) {
                // 아래 기본값
            }
        }
        return MarketDay.today(clock);   // 영업일 필드가 없으면 받은 날(한국 시간)로
    }
}
