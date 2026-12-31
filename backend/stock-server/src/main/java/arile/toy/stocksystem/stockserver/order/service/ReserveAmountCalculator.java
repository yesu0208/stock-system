package arile.toy.stocksystem.stockserver.order.service;

import arile.toy.stocksystem.common.trade.TradingCosts;
import arile.toy.stocksystem.stockserver.order.dto.LeverageRatio;
import org.springframework.stereotype.Component;

/**
 * 요율·계산은 common TradingCosts 한 곳 (원 미만 절사, 정수 연산)
 */
@Component
public class ReserveAmountCalculator {

    public long calculateFee(long amount) {
        return TradingCosts.fee(amount);
    }

    public long calculateTax(long amount) {
        return TradingCosts.sellTax(amount);
    }

    public long calculateReserveAmount(LeverageRatio leverageRatio, long orderAmount) {
        long principal = leverageRatio.isSpot() ? orderAmount : leverageRatio.calculateMarginDeposit(orderAmount);
        long fee = calculateFee(orderAmount);
        return principal + fee;
    }
}
