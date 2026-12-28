package arile.toy.stocksystem.bffserver.order.service;

import arile.toy.stocksystem.bffserver.order.dto.OrderRequest;
import arile.toy.stocksystem.bffserver.order.dto.OrderResponse;
import arile.toy.stocksystem.bffserver.order.event.OrderRequestEvent;
import arile.toy.stocksystem.bffserver.order.event.publisher.OrderRequestEventPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OrderIngressService {

    private final OrderRequestEventPublisher orderRequestEventPublisher;

    public OrderResponse receive(String username, OrderRequest request) {

        var leverageRatio = request.leverageRatioOrDefault();
        var orderExecutionType = request.orderExecutionTypeOrDefault();
        // 화면이 보내지 않았으면 여기서 만듦 → 스트림 재처리로 같은 메시지가 다시 처리돼도 주문·예약은 하나만
        var clientOrderId = request.clientOrderId() != null ? request.clientOrderId() : UUID.randomUUID().toString();

        OrderRequestEvent event = new OrderRequestEvent(
                username,
                request.stockCode(),
                request.orderType(),
                request.orderPrice(),
                request.orderQuantity(),
                leverageRatio,
                orderExecutionType,
                clientOrderId
        );

        orderRequestEventPublisher.publishOrder(event);

        return new OrderResponse(username, request.stockCode(), request.orderType(),
                request.orderPrice(), request.orderQuantity(), leverageRatio);
    }
}
