package arile.toy.stocksystem.stockserver.order.dto;

import java.util.List;
import java.util.Optional;

public interface SingleStockOrderQueue {
    void orderEnqueue(OrderDto orderDto);
    Optional<OrderDto> peekBuy();
    Optional<OrderDto> peekSell();
    OrderDto pollBuy();
    OrderDto pollSell();
    boolean removeByOrderId(Long orderId);
    List<OrderDto> snapshotRanked(OrderType orderType);

    /** 해당 방향 주문 수 */
    int size(OrderType orderType);
}
