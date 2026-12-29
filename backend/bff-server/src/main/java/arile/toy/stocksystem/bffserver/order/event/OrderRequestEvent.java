package arile.toy.stocksystem.bffserver.order.event;

import arile.toy.stocksystem.bffserver.leverage.dto.LeverageRatio;
import arile.toy.stocksystem.bffserver.order.dto.OrderExecutionType;
import arile.toy.stocksystem.bffserver.order.dto.OrderType;

public record OrderRequestEvent(
        String username,
        String stockCode,
        OrderType orderType,
        Integer orderPrice,
        Integer orderQuantity,
        LeverageRatio leverageRatio,
        OrderExecutionType orderExecutionType,
        String clientOrderId
) {
    public OrderRequestEvent(String username, String stockCode, OrderType orderType, Integer orderPrice,
                             Integer orderQuantity, LeverageRatio leverageRatio, OrderExecutionType orderExecutionType) {
        this(username, stockCode, orderType, orderPrice, orderQuantity, leverageRatio, orderExecutionType, null);
    }
}
