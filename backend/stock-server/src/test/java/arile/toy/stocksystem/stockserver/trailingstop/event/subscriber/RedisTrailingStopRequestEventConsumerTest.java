package arile.toy.stocksystem.stockserver.trailingstop.event.subscriber;

import arile.toy.stocksystem.stockserver.market.phase.StockServerMarketPhaseRegistry;
import arile.toy.stocksystem.stockserver.market.state.StockTradingState;
import arile.toy.stocksystem.stockserver.order.dto.LeverageRatio;
import arile.toy.stocksystem.stockserver.order.dto.OrderErrorCode;
import arile.toy.stocksystem.stockserver.order.validation.PreTradeCheckService;
import arile.toy.stocksystem.stockserver.trailingstop.dto.TrailingStopResultCode;
import arile.toy.stocksystem.stockserver.trailingstop.dto.TrailingStopType;
import arile.toy.stocksystem.stockserver.trailingstop.event.publisher.TrailingStopResponseEventPublisher;
import arile.toy.stocksystem.stockserver.trailingstop.event.StockServerTrailingStopRequestEvent;
import arile.toy.stocksystem.stockserver.trailingstop.service.TrailingStopService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisTemplate;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.*;

@DisplayName("[Consumer] 트레일링 스탑 등록 요청 처리(handle) 테스트")
@ExtendWith(MockitoExtension.class)
class RedisTrailingStopRequestEventConsumerTest {

    @Mock private RedisTemplate<String, Object> streamRedisTemplate;
    @Mock private TrailingStopService trailingStopService;
    @Mock private StockServerMarketPhaseRegistry registry;
    @Mock private TrailingStopResponseEventPublisher responseEventPublisher;

    private RedisTrailingStopRequestEventConsumer sut;

    @BeforeEach
    void setUp() {
        sut = new RedisTrailingStopRequestEventConsumer(streamRedisTemplate, trailingStopService, registry, responseEventPublisher,
                "trailing-stop", "trailing-stop-group", "A");
    }

    @DisplayName("값을 파싱해 트레일링 스탑 등록을 요청한다 (대소문자 무시)")
    @Test
    void givenValidRecord_whenHandling_thenRegisters() {
        given(registry.isClosed("005930")).willReturn(false);

        sut.handle(record(Map.of("leverageRatio", "x2", "trailingStopType", "sell")));

        then(trailingStopService).should().registerTrailingStop(StockServerTrailingStopRequestEvent
                .of("user", "005930", TrailingStopType.SELL, 10, 3.0, 70_000, LeverageRatio.X2));
    }

    @DisplayName("레버리지 비율이 없으면 현물로 요청한다")
    @Test
    void givenNoLeverage_whenHandling_thenSpot() {
        given(registry.isClosed("005930")).willReturn(false);

        sut.handle(record(Map.of()));

        then(trailingStopService).should().registerTrailingStop(StockServerTrailingStopRequestEvent
                .of("user", "005930", TrailingStopType.BUY, 10, 3.0, 70_000, LeverageRatio.SPOT));
    }

    @DisplayName("장이 닫혀 있으면 등록하지 않고 장 마감 결과를 발행한다")
    @Test
    void givenClosed_whenHandling_thenPublishesMarketClosed() {
        given(registry.isClosed("005930")).willReturn(true);

        sut.handle(record(Map.of()));

        then(trailingStopService).should(never()).registerTrailingStop(any());
        then(responseEventPublisher).should().publishError(
                argThat(request -> "005930".equals(request.stockCode())), eq(TrailingStopResultCode.MARKET_CLOSED));
    }

    @DisplayName("잘못된 타입·레버리지 비율이거나 장이 닫혀 있으면 등록하지 않는다")
    @Test
    void givenInvalidOrClosed_whenHandling_thenSkips() {
        given(registry.isClosed("005930")).willReturn(true);

        sut.handle(record(Map.of("trailingStopType", "HOLD")));
        sut.handle(record(Map.of("leverageRatio", "X10")));
        sut.handle(record(Map.of()));

        then(trailingStopService).should(never()).registerTrailingStop(any());
    }

    @DisplayName("트레일링 스탑 타입이 없으면 예외 없이 건너뛴다")
    @Test
    void givenMissingTrailingStopType_whenHandling_thenSkips() {
        Map<String, String> overrides = new HashMap<>();
        overrides.put("trailingStopType", null);

        assertThatNoException().isThrownBy(() -> sut.handle(record(overrides)));

        then(trailingStopService).shouldHaveNoInteractions();
        then(registry).shouldHaveNoInteractions();
    }

    @DisplayName("수량·비율·기준가가 없거나 숫자가 아니면 예외 없이 건너뛴다")
    @ParameterizedTest
    @CsvSource(value = {
            "orderQuantity, NULL",
            "orderQuantity, abc",
            "stopPercent, NULL",
            "stopPercent, abc",
            "basePrice, NULL",
            "basePrice, 1.5"
    }, nullValues = "NULL")
    void givenInvalidNumber_whenHandling_thenSkips(String field, String raw) {
        Map<String, String> overrides = new HashMap<>();
        overrides.put(field, raw);

        assertThatNoException().isThrownBy(() -> sut.handle(record(overrides)));

        then(trailingStopService).shouldHaveNoInteractions();
        then(registry).shouldHaveNoInteractions();
    }

    // 등록 사전 점검 (거래 차단·수량·금액, 금액은 처음 발동가 × 수량)
    @DisplayName("사전 점검에서 거절되면 등록하지 않고 같은 이름의 결과 코드를 발행한다")
    @Test
    void givenPreTradeRejected_whenHandling_thenPublishesMappedCode() {
        given(registry.isClosed("005930")).willReturn(false);
        PreTradeCheckService preTradeCheckService = mock(PreTradeCheckService.class);
        sut.setPreTradeCheckService(preTradeCheckService);
        given(preTradeCheckService.checkQuantityAndAmount("005930", 10, 72_100))   // 70,000 × 1.03
                .willReturn(new PreTradeCheckService.Result(OrderErrorCode.TRADING_HALTED, null));

        sut.handle(record(Map.of()));

        then(trailingStopService).should(never()).registerTrailingStop(any());
        then(responseEventPublisher).should().publishError(
                argThat(request -> "005930".equals(request.stockCode())), eq(TrailingStopResultCode.TRADING_HALTED));
    }

    @DisplayName("금액 점검은 서버 체결가로 계산한 처음 발동가 × 수량으로 하고, 초과면 AMOUNT_LIMIT_EXCEEDED")
    @Test
    void givenAmountExceeded_whenHandling_thenRejects() {
        given(registry.isClosed("005930")).willReturn(false);
        StockTradingState stockTradingState = mock(StockTradingState.class);
        sut.setStockTradingState(stockTradingState);
        given(stockTradingState.lastTradePrice("005930")).willReturn(Optional.of(71_200));
        PreTradeCheckService preTradeCheckService = mock(PreTradeCheckService.class);
        sut.setPreTradeCheckService(preTradeCheckService);
        given(preTradeCheckService.checkQuantityAndAmount("005930", 10, 73_400))   // 71,200 × 1.03 → 호가 단위 올림
                .willReturn(new PreTradeCheckService.Result(OrderErrorCode.AMOUNT_LIMIT_EXCEEDED, null));

        sut.handle(record(Map.of()));

        then(trailingStopService).shouldHaveNoInteractions();
        then(responseEventPublisher).should().publishError(any(), eq(TrailingStopResultCode.AMOUNT_LIMIT_EXCEEDED));
    }

    // 기준가는 서버가 받은 마지막 체결가
    @DisplayName("서버가 받은 체결가가 있으면 요청의 기준가 대신 그 값을 쓴다")
    @Test
    void givenServerLastPrice_whenHandling_thenUsesServerBasePrice() {
        given(registry.isClosed("005930")).willReturn(false);
        StockTradingState stockTradingState = mock(StockTradingState.class);
        sut.setStockTradingState(stockTradingState);
        given(stockTradingState.lastTradePrice("005930")).willReturn(Optional.of(71_200));

        sut.handle(record(Map.of()));

        then(trailingStopService).should().registerTrailingStop(StockServerTrailingStopRequestEvent
                .of("user", "005930", TrailingStopType.BUY, 10, 3.0, 71_200, LeverageRatio.SPOT));
    }

    @DisplayName("서버가 아직 체결가를 못 받았으면 클라이언트 기준가로 등록하지 않고 PRICE_UNAVAILABLE 로 거절한다")
    @Test
    void givenNoServerLastPrice_whenHandling_thenRejects() {
        given(registry.isClosed("005930")).willReturn(false);
        StockTradingState stockTradingState = mock(StockTradingState.class);
        sut.setStockTradingState(stockTradingState);
        given(stockTradingState.lastTradePrice("005930")).willReturn(Optional.empty());

        sut.handle(record(Map.of()));

        then(responseEventPublisher).should().publishError(any(), eq(TrailingStopResultCode.PRICE_UNAVAILABLE));
        then(trailingStopService).shouldHaveNoInteractions();
    }

    // overrides의 값이 null이면 해당 필드를 레코드에서 제거
    private MapRecord<String, Object, Object> record(Map<String, String> overrides) {
        Map<Object, Object> value = new HashMap<>();
        value.put("type", "TRAILING_STOP_CREATED");
        value.put("username", "user");
        value.put("stockCode", "005930");
        value.put("trailingStopType", "BUY");
        value.put("orderQuantity", "10");
        value.put("stopPercent", "3.0");
        value.put("basePrice", "70000");
        value.putAll(overrides);
        value.values().removeIf(v -> v == null);
        return StreamRecords.newRecord().in("trailing-stop-A").ofMap(value);
    }
}
