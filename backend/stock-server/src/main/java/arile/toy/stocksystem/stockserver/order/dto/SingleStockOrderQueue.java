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

    /** 부분 체결 후 잔량 갱신 (자리 유지, 주문장에 없으면 무시) */
    boolean replaceIfPresent(OrderDto updated);

    /** 이 주문보다 앞선 잔량 합 (없으면 -1) */
    long quantityAhead(Long orderId);

    /** 해당 방향 주문 수 */
    int size(OrderType orderType);

    /** 주문장에 있는 주문 */
    Optional<OrderDto> find(Long orderId);
}
