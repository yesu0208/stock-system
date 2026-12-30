package arile.toy.stocksystem.stockserver.order.validation;

import arile.toy.stocksystem.common.market.KrxPriceRules;
import arile.toy.stocksystem.stockserver.market.phase.StockServerMarketPhase;
import arile.toy.stocksystem.stockserver.market.phase.StockServerMarketPhaseRegistry;
import arile.toy.stocksystem.stockserver.market.state.BasePriceResolver;
import arile.toy.stocksystem.stockserver.market.state.TradingHaltService;
import arile.toy.stocksystem.stockserver.order.dto.OrderErrorCode;
import arile.toy.stocksystem.stockserver.order.dto.OrderExecutionType;
import arile.toy.stocksystem.stockserver.order.dto.OrderType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * 주문 사전 점검 (증권사·거래소의 pre-trade check)
 * 사용자 주문·자동주문·트레일링 스탑·OTOCO 등록 때 stock-server 가 최종으로 확인 (bff 는 1차 검사만)
 *
 * 순서: 거래 차단 → 애프터마켓 시장가 → 수량·금액 상한 → 호가 단위·가격제한폭 / 시장가 가격 결정
 */
@Slf4j
@Service
public class PreTradeCheckService {

    private final TradingHaltService tradingHaltService;
    private final BasePriceResolver basePriceResolver;
    private final StockServerMarketPhaseRegistry phaseRegistry;
    private final long maxQuantity;
    private final long maxAmount;

    public PreTradeCheckService(TradingHaltService tradingHaltService,
                                BasePriceResolver basePriceResolver,
                                StockServerMarketPhaseRegistry phaseRegistry,
                                @Value("${order-limits.max-quantity:1000000}") long maxQuantity,
                                @Value("${order-limits.max-amount:10000000000}") long maxAmount) {
        this.tradingHaltService = tradingHaltService;
        this.basePriceResolver = basePriceResolver;
        this.phaseRegistry = phaseRegistry;
        this.maxQuantity = maxQuantity;
        this.maxAmount = maxAmount;
    }

    /**
     * 점검 결과
     * 시장가는 매수 예약금을 최악의 가격(상한가)으로 잡고, 실제 체결가와의 차액은 체결 때 account-server 가 환급
     * @param errorCode   거절 사유 (통과면 null)
     * @param orderPrice  등록할 주문 가격: 지정가는 그대로, 시장가는 매수=상한가·매도=하한가
     */
    public record Result(OrderErrorCode errorCode, Integer orderPrice) {

        public boolean passed() {
            return errorCode == null;
        }

        static Result reject(OrderErrorCode code) {
            return new Result(code, null);
        }
    }

    /**
     * 주문 가격을 발동 때 서버가 정하는 조건부 주문(트레일링 스탑)용: 거래 차단·수량 상한·금액 상한
     * 호가 단위·가격제한폭은 보지 않음 (발동가는 서버가 호가 단위에 맞춰 계산)
     * @param referencePrice 금액 계산에 쓸 가격 (트레일링 스탑은 처음 발동가)
     */
    public Result checkQuantityAndAmount(String stockCode, Integer quantity, int referencePrice) {
        if (tradingHaltService.haltReason(stockCode).isPresent()) {
            return Result.reject(OrderErrorCode.TRADING_HALTED);
        }
        if (quantity == null || quantity <= 0 || quantity > maxQuantity) {
            return Result.reject(OrderErrorCode.QUANTITY_LIMIT_EXCEEDED);
        }
        if ((long) referencePrice * quantity > maxAmount) {
            return Result.reject(OrderErrorCode.AMOUNT_LIMIT_EXCEEDED);
        }
        return new Result(null, null);
    }

    public Result check(String stockCode, OrderType orderType, OrderExecutionType executionType,
                        Integer price, Integer quantity) {

        if (tradingHaltService.haltReason(stockCode).isPresent()) {
            return Result.reject(OrderErrorCode.TRADING_HALTED);
        }

        boolean market = executionType == OrderExecutionType.MARKET;
        if (market && phaseRegistry.getPhase(stockCode) == StockServerMarketPhase.AFTER) {
            // 애프터마켓(16:00~20:00)은 지정가만 가능 (거래소도 시장가를 받지 않음)
            return Result.reject(OrderErrorCode.MARKET_ORDER_NOT_ALLOWED);
        }

        if (quantity == null || quantity <= 0 || quantity > maxQuantity) {
            return Result.reject(OrderErrorCode.QUANTITY_LIMIT_EXCEEDED);
        }

        Optional<Integer> basePrice = basePriceResolver.resolve(stockCode);

        int orderPrice;
        if (market) {
            if (basePrice.isEmpty()) {
                return Result.reject(OrderErrorCode.PRICE_UNAVAILABLE);
            }
            orderPrice = orderType == OrderType.BUY
                    ? KrxPriceRules.upperLimit(basePrice.get())
                    : KrxPriceRules.lowerLimit(basePrice.get());
        } else {
            if (price == null || !KrxPriceRules.isOnTick(price)) {
                return Result.reject(OrderErrorCode.INVALID_TICK_SIZE);
            }
            if (basePrice.isPresent() && !KrxPriceRules.withinLimits(price, basePrice.get())) {
                return Result.reject(OrderErrorCode.PRICE_OUT_OF_RANGE);
            }
            orderPrice = price;
        }

        if ((long) orderPrice * quantity > maxAmount) {
            return Result.reject(OrderErrorCode.AMOUNT_LIMIT_EXCEEDED);
        }
        return new Result(null, orderPrice);
    }
}
