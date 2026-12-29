package arile.toy.stocksystem.stockserver.order.dto;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class OrderQueueRegistry {
    private final ConcurrentHashMap<String, InMemorySingleStockOrderQueue> orderQueues = new ConcurrentHashMap<>();

    private InMemorySingleStockOrderQueue book(String stockCode) {
        return orderQueues.computeIfAbsent(stockCode, key -> new InMemorySingleStockOrderQueue());
    }

    public void orderEnqueue(OrderDto orderDto) {
        book(orderDto.stockCode()).orderEnqueue(orderDto);
    }

    public void orderCancel(Long orderId, String stockCode) {
        book(stockCode).removeByOrderId(orderId);
    }

    public Optional<OrderDto> peekBuy(String stockCode) {
        return book(stockCode).peekBuy();
    }

    public Optional<OrderDto> peekSell(String stockCode) {
        return book(stockCode).peekSell();
    }

    public OrderDto pollBuy(String stockCode) {
        return book(stockCode).pollBuy();
    }

    public OrderDto pollSell(String stockCode) {
        return book(stockCode).pollSell();
    }

    public List<OrderDto> snapshotRanked(String stockCode, OrderType orderType) {
        return book(stockCode).snapshotRanked(orderType);
    }

    /** 부분 체결 후 잔량 갱신 (자리 유지, 그 사이 취소되어 없으면 되살리지 않음) */
    public boolean replaceIfPresent(OrderDto updated) {
        return book(updated.stockCode()).replaceIfPresent(updated);
    }

    /** 이 주문보다 앞선 잔량 합 (없으면 -1) */
    public long quantityAhead(String stockCode, Long orderId) {
        return book(stockCode).quantityAhead(orderId);
    }

    /** 주문장에 있는 주문 */
    public Optional<OrderDto> find(String stockCode, Long orderId) {
        return book(stockCode).find(orderId);
    }

    /** 해당 종목·방향 주문 수 */
    public int size(String stockCode, OrderType orderType) {
        return book(stockCode).size(orderType);
    }
}
