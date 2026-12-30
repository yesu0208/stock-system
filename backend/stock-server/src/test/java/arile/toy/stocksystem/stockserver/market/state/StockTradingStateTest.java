package arile.toy.stocksystem.stockserver.market.state;

import arile.toy.stocksystem.stockserver.external.stock.message.TradePriceTickMessage;
import arile.toy.stocksystem.stockserver.external.stock.parser.TradePriceTickParser.TickMeta;
import arile.toy.stocksystem.stockserver.market.state.StockTradingState.TickKind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@DisplayName("[State] 종목 거래 상태 테스트")
class StockTradingStateTest {

    private static TradePriceTickMessage tick(int curPrice, int prevClosePrice) {
        return new TradePriceTickMessage(null, "005930", "093000", curPrice, curPrice - prevClosePrice, prevClosePrice,
                "0.00", 0, 0, 0, 1, 1, 1L, 0, 0, "1", 0);
    }

    private StockTradingState stateAt(String instant) {
        StockTradingState state = new StockTradingState();
        state.clock = Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
        return state;
    }

    @Test
    @DisplayName("틱의 기준가는 그 틱의 영업일에만 유효하다 (영업일이 없으면 받은 날 한국 시간)")
    void basePriceByBusinessDate() {
        StockTradingState state = stateAt("2026-12-24T01:00:00Z");   // 한국 12-24 10:00

        state.onTick(tick(70_000, 69_000), new TickMeta("20261224", false, "0"));
        assertThat(state.tickBasePrice("005930", LocalDate.of(2026, 12, 24))).contains(69_000);
        assertThat(state.tickBasePrice("005930", LocalDate.of(2026, 12, 25))).isEmpty();

        state.onTick(tick(71_000, 70_000), TickMeta.UNKNOWN);
        assertThat(state.tickBasePrice("005930", LocalDate.of(2026, 12, 24))).contains(70_000);
    }

    @Test
    @DisplayName("거래정지(TRHT_YN=Y)·VI(시간 구분 C) 표시는 다음 정상 틱에서 풀리고, 그 종목 틱이 5분 넘게 없으면 VI 표시만 해제")
    void haltAndVi() {
        StockTradingState state = stateAt("2026-12-24T01:00:00Z");

        state.onTick(tick(70_000, 69_000), new TickMeta(null, true, "C"));
        assertThat(state.isExchangeHalted("005930")).isTrue();
        assertThat(state.isViActive("005930")).isTrue();

        state.clock = Clock.fixed(Instant.parse("2026-12-24T01:06:00Z"), ZoneOffset.UTC);
        assertThat(state.isViActive("005930")).isFalse();   // 해제 신호를 못 받아도 틱이 5분 넘게 없으면 해제

        state.onTick(tick(70_000, 69_000), new TickMeta(null, false, "0"));
        assertThat(state.isExchangeHalted("005930")).isFalse();
    }

    @Test
    @DisplayName("마지막 실제 체결가는 예상가·VI 틱을 빼고 기억한다")
    void lastTradePrice() {
        StockTradingState state = stateAt("2026-12-24T01:00:00Z");
        assertThat(state.lastTradePrice("005930")).isEmpty();

        state.onTick(tick(70_000, 69_000), TickMeta.UNKNOWN);
        state.onTick(tick(72_000, 69_000), new TickMeta(null, false, "C"));   // VI 예상가
        state.onTick(tick(73_000, 69_000), new TickMeta(null, false, "B"));   // 장전 예상가

        assertThat(state.lastTradePrice("005930")).contains(70_000);
    }

    @Test
    @DisplayName("VI·거래정지 상태는 바뀔 때만 Redis 에 적고 지운다 (VI 5분, 거래정지 1일 TTL)")
    void mirrorOnTransitionOnly() {
        StockTradingState state = stateAt("2026-12-24T01:00:00Z");
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        given(redis.opsForValue()).willReturn(ops);
        state.setRedisTemplate(redis);

        state.onTick(tick(70_000, 69_000), new TickMeta(null, true, "C"));
        state.onTick(tick(70_000, 69_000), new TickMeta(null, true, "C"));   // 같은 상태: 다시 쓰지 않음

        verify(ops, times(1)).set("trading:vi:005930", "1", Duration.ofMinutes(5));
        verify(ops, times(1)).set("trading:exchange-halt:005930", "1", Duration.ofDays(1));

        state.onTick(tick(70_000, 69_000), new TickMeta(null, false, "0"));
        verify(redis).delete("trading:vi:005930");
        verify(redis).delete("trading:exchange-halt:005930");

        state.onTick(tick(70_100, 69_000), new TickMeta(null, false, "0"));   // 정상 → 정상: 아무것도 안 함
        verify(redis, times(2)).delete(anyString());
    }

    @Test
    @DisplayName("Redis 기록이 실패해도 틱 처리는 계속된다 (표시용)")
    void mirrorFailureIgnored() {
        StockTradingState state = stateAt("2026-12-24T01:00:00Z");
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        given(redis.opsForValue()).willReturn(ops);
        willThrow(new QueryTimeoutException("down")).given(ops).set(anyString(), anyString(), any(Duration.class));
        state.setRedisTemplate(redis);

        assertThatNoException().isThrownBy(() -> state.onTick(tick(70_000, 69_000), new TickMeta(null, false, "C")));
        assertThat(state.isViActive("005930")).isTrue();
        verify(redis, never()).delete(anyString());
    }

    @Test
    @DisplayName("마지막 체결 틱 이후 지난 시간 (한 번도 없으면 최댓값)")
    void lastTick() {
        StockTradingState state = stateAt("2026-12-24T01:00:00Z");
        assertThat(state.millisSinceLastTick()).isEqualTo(Long.MAX_VALUE);

        state.onTick(tick(70_000, 69_000), TickMeta.UNKNOWN);
        state.clock = Clock.fixed(Instant.parse("2026-12-24T01:00:30Z"), ZoneOffset.UTC);
        assertThat(state.millisSinceLastTick()).isEqualTo(30_000);
    }

    private static final String CODE = "005930";
    private static final TickMeta REGULAR = new TickMeta("20261224", false, "0", "20", "2");
    private static final TickMeta AFTER_CLOSE_PRICE = new TickMeta("20261224", false, "0", "31", "5");

    private static void at(StockTradingState state, String instant) {
        state.clock = Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
    }

    @Test
    @DisplayName("종가 단일가: 호가가 먼저 0 으로 돌아와도 다음 보통 매매 체결 틱이 단일가 체결이고, 그다음부터 접속매매")
    void closingAuction_quoteFirst() {
        StockTradingState state = stateAt("2026-12-24T06:19:59Z");   // 15:19:59
        state.onQuote(CODE, "0", null);
        at(state, "2026-12-24T06:20:00Z");
        state.onQuote(CODE, "A", null);
        assertThat(state.isAuctionPending(CODE)).isTrue();

        at(state, "2026-12-24T06:30:05Z");
        state.onQuote(CODE, "0", null);   // 호가 먼저 복귀
        assertThat(state.isAuctionPending(CODE)).isTrue();

        assertThat(state.onTick(tick(176_100, 181_100), REGULAR)).isEqualTo(TickKind.AUCTION);
        assertThat(state.isAuctionPending(CODE)).isFalse();
        assertThat(state.onTick(tick(176_100, 181_100), REGULAR)).isEqualTo(TickKind.CONTINUOUS);
    }

    @Test
    @DisplayName("종가 단일가: 체결 틱이 먼저 오고 동시호가 호가(A)가 늦게 와도 단일가 대기를 다시 켜지 않는다")
    void closingAuction_tradeFirst() {
        StockTradingState state = stateAt("2026-12-24T06:20:00Z");
        state.onQuote(CODE, "A", null);

        at(state, "2026-12-24T06:30:10Z");
        assertThat(state.onTick(tick(176_100, 181_100), REGULAR)).isEqualTo(TickKind.AUCTION);
        state.onQuote(CODE, "A", null);   // 늦게 온 동시호가 호가
        state.onQuote(CODE, "0", null);

        assertThat(state.isAuctionPending(CODE)).isFalse();
    }

    @Test
    @DisplayName("장후 시간외 종가(장운영 31) 틱은 다루지 않는 틱이고 단일가 대기를 소비하지 않으며 마지막 체결가도 바꾸지 않는다")
    void afterHoursClosePrice_isOther() {
        StockTradingState state = stateAt("2026-12-24T06:40:00Z");
        state.onTick(tick(176_100, 181_100), REGULAR);
        state.onQuote(CODE, "A", null);

        assertThat(state.onTick(tick(177_000, 181_100), AFTER_CLOSE_PRICE)).isEqualTo(TickKind.OTHER);
        assertThat(state.isAuctionPending(CODE)).isTrue();
        assertThat(state.lastTradePrice(CODE)).contains(176_100);
    }

    @Test
    @DisplayName("개장 동시호가는 9시 정각 초기화 뒤에도 단일가 대기가 남아 시가 체결 틱을 단일가로 처리한다")
    void openingAuction_survivesNineReset() {
        StockTradingState state = stateAt("2026-12-23T23:50:05Z");   // 08:50:05
        state.onQuote(CODE, "B", 181_100);

        at(state, "2026-12-24T00:00:00Z");
        state.resetContinuity(CODE);
        assertThat(state.isAuctionPending(CODE)).isTrue();

        at(state, "2026-12-24T00:00:07Z");
        assertThat(state.onTick(tick(180_000, 181_100), REGULAR)).isEqualTo(TickKind.AUCTION);
        state.onQuote(CODE, "B", null);   // 9시 초기화 뒤 늦게 온 동시호가 호가
        assertThat(state.isAuctionPending(CODE)).isFalse();
    }

    @Test
    @DisplayName("접속매매 확인: 이 단계에서 받은 호가(0)와 보통 매매 체결 틱이 모두 있어야 하고, 호가가 5분 넘게 없으면 다시 모름")
    void continuity() {
        StockTradingState state = stateAt("2026-12-24T00:10:00Z");
        assertThat(state.isContinuous(CODE)).isFalse();   // 재기동 직후: 상태 모름 → 기다림

        state.onQuote(CODE, "0", null);
        assertThat(state.isContinuous(CODE)).isFalse();   // 체결 틱이 아직 없음
        state.onTick(tick(70_000, 69_000), REGULAR);
        assertThat(state.isContinuous(CODE)).isTrue();

        state.resetContinuity(CODE);
        assertThat(state.isContinuous(CODE)).isFalse();   // 장 단계가 바뀌면 새 틱이 와야 함

        state.onQuote(CODE, "0", null);
        state.onTick(tick(70_000, 69_000), REGULAR);
        at(state, "2026-12-24T00:15:01Z");
        assertThat(state.isContinuous(CODE)).isFalse();   // 호가가 5분 넘게 없음
    }

    @Test
    @DisplayName("VI: 호가 시간 구분 C 로 바뀌면 VI·단일가 대기, 호가가 0 으로 돌아오면 VI 해제, 다음 체결 틱이 VI 해제 단일가")
    void vi_releasedByQuote() {
        StockTradingState state = stateAt("2026-12-24T01:00:00Z");
        state.onQuote(CODE, "0", null);
        state.onQuote(CODE, "C", null);
        assertThat(state.isViActive(CODE)).isTrue();
        assertThat(state.isContinuous(CODE)).isFalse();

        at(state, "2026-12-24T01:02:10Z");
        state.onQuote(CODE, "0", null);
        assertThat(state.isViActive(CODE)).isFalse();
        assertThat(state.isAuctionPending(CODE)).isTrue();

        assertThat(state.onTick(tick(75_000, 69_000), REGULAR)).isEqualTo(TickKind.AUCTION);
    }

    @Test
    @DisplayName("VI 중 종가 동시호가로 넘어가면 VI 표시는 풀리고 단일가 대기는 종가 체결까지 이어진다")
    void vi_intoClosingCall() {
        StockTradingState state = stateAt("2026-12-24T06:18:00Z");
        state.onQuote(CODE, "C", null);

        at(state, "2026-12-24T06:20:00Z");
        state.onQuote(CODE, "A", null);
        assertThat(state.isViActive(CODE)).isFalse();
        assertThat(state.isAuctionPending(CODE)).isTrue();

        at(state, "2026-12-24T06:30:05Z");
        assertThat(state.onTick(tick(176_100, 181_100), REGULAR)).isEqualTo(TickKind.AUCTION);
    }

    @Test
    @DisplayName("애프터마켓 시작: 남은 단일가 대기·VI 를 지우고, 새 호가·체결 틱으로 접속매매를 확인한다")
    void afterMarket() {
        StockTradingState state = stateAt("2026-12-24T06:50:00Z");
        state.onQuote(CODE, "C", null);

        at(state, "2026-12-24T07:00:05Z");
        state.resetForAfterMarket(CODE);
        assertThat(state.isAuctionPending(CODE)).isFalse();
        assertThat(state.isViActive(CODE)).isFalse();

        state.onQuote(CODE, "0", null);
        assertThat(state.onTick(tick(176_500, 181_100), REGULAR)).isEqualTo(TickKind.CONTINUOUS);
        assertThat(state.isContinuous(CODE)).isTrue();
    }

    @Test
    @DisplayName("호가 기준가는 한국 시간 08:30 이후 받은 것만 쓰고, 오늘 체결 틱의 기준가가 있으면 그것을 먼저 쓴다")
    void quoteBasePrice() {
        LocalDate today = LocalDate.of(2026, 12, 24);
        StockTradingState state = stateAt("2026-12-23T23:29:59Z");   // 08:29:59
        state.onQuote(CODE, "0", 180_000);
        assertThat(state.tickBasePrice(CODE, today)).isEmpty();

        at(state, "2026-12-23T23:30:00Z");
        state.onQuote(CODE, "B", 181_100);
        assertThat(state.tickBasePrice(CODE, today)).contains(181_100);

        state.onTick(tick(182_000, 181_000), REGULAR);
        assertThat(state.tickBasePrice(CODE, today)).contains(181_000);
    }
}
