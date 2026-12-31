package arile.toy.stocksystem.stockserver.order.validation;

import arile.toy.stocksystem.stockserver.market.phase.StockServerMarketPhase;
import arile.toy.stocksystem.stockserver.market.phase.StockServerMarketPhaseRegistry;
import arile.toy.stocksystem.stockserver.market.state.BasePriceResolver;
import arile.toy.stocksystem.stockserver.market.state.TradingHaltService;
import arile.toy.stocksystem.stockserver.order.dto.OrderErrorCode;
import arile.toy.stocksystem.stockserver.order.dto.OrderExecutionType;
import arile.toy.stocksystem.stockserver.order.dto.OrderType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

@DisplayName("[Validation] 주문 사전 점검 테스트")
class PreTradeCheckServiceTest {

    private static final String CODE = "005930";

    private TradingHaltService haltService;
    private BasePriceResolver basePriceResolver;
    private StockServerMarketPhaseRegistry phaseRegistry;
    private PreTradeCheckService sut;

    @BeforeEach
    void setUp() {
        haltService = mock(TradingHaltService.class);
        basePriceResolver = mock(BasePriceResolver.class);
        phaseRegistry = new StockServerMarketPhaseRegistry();
        phaseRegistry.setPhase(CODE, StockServerMarketPhase.OPEN);
        given(haltService.haltReason(CODE)).willReturn(Optional.empty());
        given(basePriceResolver.resolve(CODE)).willReturn(Optional.of(70_000));
        sut = new PreTradeCheckService(haltService, basePriceResolver, phaseRegistry, 1_000_000, 10_000_000_000L);
    }

    private PreTradeCheckService.Result limit(int price, int qty) {
        return sut.check(CODE, OrderType.BUY, OrderExecutionType.LIMIT, price, qty);
    }

    @Test
    @DisplayName("호가 단위·가격제한폭(기준가 ±30%) 안의 지정가는 통과하고 가격은 그대로")
    void validLimit() {
        assertThat(limit(70_100, 10)).isEqualTo(new PreTradeCheckService.Result(null, 70_100));
        assertThat(limit(91_000, 1).passed()).isTrue();    // 상한가
        assertThat(limit(49_000, 1).passed()).isTrue();    // 하한가
    }

    @Test
    @DisplayName("호가 단위가 아니면 INVALID_TICK_SIZE, 제한폭 밖이면 PRICE_OUT_OF_RANGE")
    void invalidPrice() {
        assertThat(limit(70_150, 1).errorCode()).isEqualTo(OrderErrorCode.INVALID_TICK_SIZE);
        assertThat(limit(91_100, 1).errorCode()).isEqualTo(OrderErrorCode.PRICE_OUT_OF_RANGE);
        assertThat(limit(48_900, 1).errorCode()).isEqualTo(OrderErrorCode.PRICE_OUT_OF_RANGE);
    }

    @Test
    @DisplayName("기준가를 모르면 호가 단위만 확인한다 (제한폭은 건너뜀)")
    void unknownBase_tickOnly() {
        given(basePriceResolver.resolve(CODE)).willReturn(Optional.empty());

        assertThat(limit(200_000, 1).passed()).isTrue();
        assertThat(limit(70_150, 1).errorCode()).isEqualTo(OrderErrorCode.INVALID_TICK_SIZE);
    }

    @Test
    @DisplayName("수량 0 이하·상한 초과는 QUANTITY_LIMIT_EXCEEDED, 금액 상한 초과는 AMOUNT_LIMIT_EXCEEDED")
    void limits() {
        assertThat(limit(70_000, 0).errorCode()).isEqualTo(OrderErrorCode.QUANTITY_LIMIT_EXCEEDED);
        assertThat(limit(70_000, 1_000_001).errorCode()).isEqualTo(OrderErrorCode.QUANTITY_LIMIT_EXCEEDED);
        assertThat(limit(70_000, 150_000).errorCode()).isEqualTo(OrderErrorCode.AMOUNT_LIMIT_EXCEEDED);   // 105억
    }

    @Test
    @DisplayName("시장가는 받은 가격(상대편 최우선 호가) 그대로 지정가와 같이 점검한다")
    void marketUsesGivenPrice() {
        assertThat(sut.check(CODE, OrderType.BUY, OrderExecutionType.MARKET, 70_100, 10))
                .isEqualTo(new PreTradeCheckService.Result(null, 70_100));
        assertThat(sut.check(CODE, OrderType.SELL, OrderExecutionType.MARKET, 69_900, 10).orderPrice()).isEqualTo(69_900);
        assertThat(sut.check(CODE, OrderType.BUY, OrderExecutionType.MARKET, 70_150, 1).errorCode())
                .isEqualTo(OrderErrorCode.INVALID_TICK_SIZE);
        assertThat(sut.check(CODE, OrderType.BUY, OrderExecutionType.MARKET, null, 1).errorCode())
                .isEqualTo(OrderErrorCode.INVALID_TICK_SIZE);
        assertThat(sut.check(CODE, OrderType.BUY, OrderExecutionType.MARKET, 91_100, 1).errorCode())
                .isEqualTo(OrderErrorCode.PRICE_OUT_OF_RANGE);
        assertThat(sut.check(CODE, OrderType.BUY, OrderExecutionType.MARKET, 70_000, 150_000).errorCode())
                .isEqualTo(OrderErrorCode.AMOUNT_LIMIT_EXCEEDED);
    }

    @Test
    @DisplayName("시장가는 기준가를 몰라도 호가 단위만 확인하고 받는다")
    void marketUnknownBase() {
        given(basePriceResolver.resolve(CODE)).willReturn(Optional.empty());
        assertThat(sut.check(CODE, OrderType.BUY, OrderExecutionType.MARKET, 70_100, 1).passed()).isTrue();
    }

    @Test
    @DisplayName("애프터마켓이면 시장가는 MARKET_ORDER_NOT_ALLOWED (지정가는 가능)")
    void marketRejectedAfterMarket() {
        phaseRegistry.setPhase(CODE, StockServerMarketPhase.AFTER);
        assertThat(sut.check(CODE, OrderType.BUY, OrderExecutionType.MARKET, 70_000, 1).errorCode())
                .isEqualTo(OrderErrorCode.MARKET_ORDER_NOT_ALLOWED);
        assertThat(limit(70_000, 1).passed()).isTrue();
    }

    // 트레일링 스탑처럼 가격을 나중에 정하는 등록
    @Test
    @DisplayName("발동가를 나중에 정하는 점검: 거래 차단 → TRADING_HALTED, 수량 0·상한 초과 → QUANTITY_LIMIT_EXCEEDED, 기준 가격 × 수량 상한 초과 → AMOUNT_LIMIT_EXCEEDED")
    void quantityAndAmount() {
        assertThat(sut.checkQuantityAndAmount(CODE, 10, 70_000).passed()).isTrue();
        assertThat(sut.checkQuantityAndAmount(CODE, 0, 70_000).errorCode()).isEqualTo(OrderErrorCode.QUANTITY_LIMIT_EXCEEDED);
        assertThat(sut.checkQuantityAndAmount(CODE, 1_000_001, 70_000).errorCode()).isEqualTo(OrderErrorCode.QUANTITY_LIMIT_EXCEEDED);
        assertThat(sut.checkQuantityAndAmount(CODE, null, 70_000).errorCode()).isEqualTo(OrderErrorCode.QUANTITY_LIMIT_EXCEEDED);
        assertThat(sut.checkQuantityAndAmount(CODE, 150_000, 70_000).errorCode()).isEqualTo(OrderErrorCode.AMOUNT_LIMIT_EXCEEDED);   // 105억
        assertThat(sut.checkQuantityAndAmount(CODE, 1_000_000, 10_000).passed()).isTrue();   // 정확히 100억

        given(haltService.haltReason(CODE)).willReturn(Optional.of(TradingHaltService.HaltReason.FEED_STALE));
        assertThat(sut.checkQuantityAndAmount(CODE, 10, 70_000).errorCode()).isEqualTo(OrderErrorCode.TRADING_HALTED);
    }

    @Test
    @DisplayName("거래 차단(긴급 차단·거래정지·시세 멈춤)이면 가장 먼저 TRADING_HALTED")
    void halted() {
        given(haltService.haltReason(CODE)).willReturn(Optional.of(TradingHaltService.HaltReason.MANUAL_ALL));

        assertThat(limit(70_150, 0).errorCode()).isEqualTo(OrderErrorCode.TRADING_HALTED);
    }
}
