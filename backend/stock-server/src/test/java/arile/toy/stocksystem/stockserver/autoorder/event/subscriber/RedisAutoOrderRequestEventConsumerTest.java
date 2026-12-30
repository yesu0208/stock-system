package arile.toy.stocksystem.stockserver.autoorder.event.subscriber;

import arile.toy.stocksystem.stockserver.autoorder.dto.AutoOrderResultCode;
import arile.toy.stocksystem.stockserver.autoorder.dto.AutoOrderType;
import arile.toy.stocksystem.stockserver.autoorder.event.publisher.AutoOrderResponseEventPublisher;
import arile.toy.stocksystem.stockserver.autoorder.event.StockServerAutoOrderRequestEvent;
import arile.toy.stocksystem.stockserver.autoorder.service.AutoOrderService;
import arile.toy.stocksystem.stockserver.market.phase.StockServerMarketPhaseRegistry;
import arile.toy.stocksystem.stockserver.order.dto.LeverageRatio;
import arile.toy.stocksystem.stockserver.order.dto.OrderErrorCode;
import arile.toy.stocksystem.stockserver.order.dto.OrderExecutionType;
import arile.toy.stocksystem.stockserver.order.dto.OrderType;
import arile.toy.stocksystem.stockserver.order.validation.PreTradeCheckService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.*;

@DisplayName("[Consumer] 자동주문 요청 컨슈머 설정·파싱 테스트")
@ExtendWith(MockitoExtension.class)
class RedisAutoOrderRequestEventConsumerTest {

    @Mock private RedisTemplate<String, Object> streamRedisTemplate;
    @Mock private AutoOrderService autoOrderService;
    @Mock private StockServerMarketPhaseRegistry registry;
    @Mock private AutoOrderResponseEventPublisher responseEventPublisher;

    private RedisAutoOrderRequestEventConsumer sut;

    @BeforeEach
    void setUp() {
        sut = new RedisAutoOrderRequestEventConsumer(
                streamRedisTemplate, autoOrderService, registry, responseEventPublisher, "auto-order", "auto-order-group", "1");
    }

    @DisplayName("스트림 키·그룹·이벤트 타입·키 구분자·DLQ를 자동주문용으로 설정한다")
    @Test
    void whenCreated_thenConfiguresAutoOrderStream() {
        assertThat(ReflectionTestUtils.getField(sut, "streamKey")).isEqualTo("auto-order-1");
        assertThat(ReflectionTestUtils.getField(sut, "group")).isEqualTo("auto-order-group");
        assertThat(ReflectionTestUtils.getField(sut, "eventType")).isEqualTo("AUTO_ORDER_CREATED");
        // 키 구분자는 공통 기반 클래스에서 처리 상태·재시도 키 접두사로 만들어 둔다 (processed:{구분자}:{스트림}:)
        assertThat(sut.processedKeyPrefix()).startsWith("processed:autoOrder:");
        assertThat(ReflectionTestUtils.getField(sut, "retryKeyPrefix").toString()).startsWith("retry:autoOrder:");
        assertThat(ReflectionTestUtils.getField(sut, "dlqStreamKey")).isEqualTo("auto-order-dlq");
    }

    @DisplayName("정상 레코드는 파싱해 자동주문을 등록한다 (소문자 값도 파싱)")
    @Test
    void givenValidRecord_whenHandling_thenRegistersAutoOrder() {
        Map<Object, Object> value = autoOrderValue();
        value.put("autoOrderType", "sell");

        sut.handle(record(value));

        then(autoOrderService).should().registerAutoOrder(StockServerAutoOrderRequestEvent.of(
                "user", "005930", AutoOrderType.SELL, 69_000, 68_500, 10, LeverageRatio.X2));
    }

    @DisplayName("레버리지가 없으면 SPOT으로 간주한다")
    @Test
    void givenNoLeverage_whenHandling_thenSpot() {
        Map<Object, Object> value = autoOrderValue();
        value.remove("leverageRatio");

        sut.handle(record(value));

        then(autoOrderService).should().registerAutoOrder(StockServerAutoOrderRequestEvent.of(
                "user", "005930", AutoOrderType.BUY, 69_000, 68_500, 10, LeverageRatio.SPOT));
    }

    @DisplayName("자동주문 유형 또는 레버리지 값이 잘못되면 등록하지 않는다")
    @Test
    void givenInvalidEnum_whenHandling_thenSkips() {
        Map<Object, Object> invalidType = autoOrderValue();
        invalidType.put("autoOrderType", "HOLD");
        Map<Object, Object> invalidLeverage = autoOrderValue();
        invalidLeverage.put("leverageRatio", "X10");

        sut.handle(record(invalidType));
        sut.handle(record(invalidLeverage));

        then(autoOrderService).shouldHaveNoInteractions();
    }

    @DisplayName("장이 닫힌 종목이면 등록하지 않고 장 마감 결과를 발행한다")
    @Test
    void givenMarketClosed_whenHandling_thenSkipsAndPublishesMarketClosed() {
        given(registry.isClosed("005930")).willReturn(true);

        sut.handle(record(autoOrderValue()));

        then(autoOrderService).shouldHaveNoInteractions();
        then(responseEventPublisher).should().publishError(
                argThat(request -> "005930".equals(request.stockCode())), eq(AutoOrderResultCode.MARKET_CLOSED));
    }

    @DisplayName("자동 주문 타입이 없으면 예외 없이 건너뛴다 (재시도·DLQ 방지)")
    @Test
    void givenMissingType_whenHandling_thenSkips() {
        Map<Object, Object> value = autoOrderValue();
        value.remove("autoOrderType");

        assertThatNoException().isThrownBy(() -> sut.handle(record(value)));

        then(autoOrderService).should(never()).registerAutoOrder(any());
        then(registry).shouldHaveNoInteractions();
    }

    @DisplayName("주문가·발동가·수량이 없거나 숫자가 아니면 등록하지 않고 건너뛴다")
    @ParameterizedTest(name = "{0} = {1}")
    @CsvSource(value = {"orderPrice, NULL", "triggerPrice, NULL", "orderQuantity, NULL", "orderPrice, abc"},
            nullValues = "NULL")
    void givenMissingOrInvalidNumber_whenHandling_thenSkips(String field, String rawValue) {
        Map<Object, Object> value = autoOrderValue();
        if (rawValue == null) {
            value.remove(field);
        } else {
            value.put(field, rawValue);
        }

        sut.handle(record(value));

        then(autoOrderService).should(never()).registerAutoOrder(any());
        then(registry).shouldHaveNoInteractions();
    }

    private Map<Object, Object> autoOrderValue() {
        Map<Object, Object> value = new HashMap<>();
        value.put("type", "AUTO_ORDER_CREATED");
        value.put("username", "user");
        value.put("stockCode", "005930");
        value.put("autoOrderType", "BUY");
        value.put("triggerPrice", "69000");
        value.put("orderPrice", "68500");
        value.put("orderQuantity", "10");
        value.put("leverageRatio", "X2");
        return value;
    }

    // 등록 사전 점검
    @DisplayName("사전 점검에서 거절되면 등록하지 않고 같은 이름의 결과 코드를 발행한다")
    @Test
    void givenPreTradeRejected_whenHandling_thenPublishesMappedCode() {
        PreTradeCheckService preTradeCheckService = mock(PreTradeCheckService.class);
        sut.setPreTradeCheckService(preTradeCheckService);
        given(preTradeCheckService.check("005930", OrderType.BUY, OrderExecutionType.LIMIT, 68_500, 10))
                .willReturn(new PreTradeCheckService.Result(OrderErrorCode.INVALID_TICK_SIZE, null));

        sut.handle(record(autoOrderValue()));

        then(autoOrderService).shouldHaveNoInteractions();
        then(responseEventPublisher).should().publishError(
                argThat(request -> "005930".equals(request.stockCode())), eq(AutoOrderResultCode.INVALID_TICK_SIZE));
    }

    @DisplayName("사전 점검을 통과하면 그대로 등록한다 (매도 자동주문은 매도로 점검)")
    @Test
    void givenPreTradePassed_whenHandling_thenRegisters() {
        PreTradeCheckService preTradeCheckService = mock(PreTradeCheckService.class);
        sut.setPreTradeCheckService(preTradeCheckService);
        given(preTradeCheckService.check("005930", OrderType.SELL, OrderExecutionType.LIMIT, 68_500, 10))
                .willReturn(new PreTradeCheckService.Result(null, 68_500));
        Map<Object, Object> value = autoOrderValue();
        value.put("autoOrderType", "SELL");

        sut.handle(record(value));

        then(autoOrderService).should().registerAutoOrder(StockServerAutoOrderRequestEvent.of(
                "user", "005930", AutoOrderType.SELL, 69_000, 68_500, 10, LeverageRatio.X2));
    }

    @DisplayName("주문 오류 코드 → 자동주문 결과 코드 변환 (같은 이름이 없으면 INTERNAL_ERROR)")
    @Test
    void whenMappingOrderError_thenSameNameOrInternalError() {
        assertThat(AutoOrderResultCode.fromOrderError(OrderErrorCode.TRADING_HALTED)).isEqualTo(AutoOrderResultCode.TRADING_HALTED);
        assertThat(AutoOrderResultCode.fromOrderError(OrderErrorCode.PRICE_OUT_OF_RANGE)).isEqualTo(AutoOrderResultCode.PRICE_OUT_OF_RANGE);
        assertThat(AutoOrderResultCode.fromOrderError(OrderErrorCode.MARKET_ORDER_NOT_ALLOWED)).isEqualTo(AutoOrderResultCode.INTERNAL_ERROR);
    }

    private MapRecord<String, Object, Object> record(Map<Object, Object> value) {
        return StreamRecords.newRecord()
                .in("auto-order-1")
                .withId(RecordId.of("1-0"))
                .ofMap(value);
    }
}
