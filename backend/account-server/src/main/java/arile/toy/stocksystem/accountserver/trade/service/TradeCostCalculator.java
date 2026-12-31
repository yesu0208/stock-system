package arile.toy.stocksystem.accountserver.trade.service;

import arile.toy.stocksystem.common.trade.TradingCosts;
import org.springframework.stereotype.Component;

/**
 * 요율·계산은 TradingCosts 한 곳 (원 미만 절사, 정수 연산)
 */
@Component
public class TradeCostCalculator {

    public long calculateFee(long amount) {
        return TradingCosts.fee(amount);
    }

    public long calculateTax(long amount) {
        return TradingCosts.sellTax(amount);
    }
}
