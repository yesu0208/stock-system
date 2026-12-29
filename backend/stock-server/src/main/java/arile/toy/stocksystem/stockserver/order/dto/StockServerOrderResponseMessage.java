package arile.toy.stocksystem.stockserver.order.dto;

import java.time.Instant;

public record StockServerOrderResponseMessage(
        Long orderId,
        String username,
        String stockCode,
        OrderType orderType,
        LeverageRatio leverageRatio,
        Integer orderPrice,
        Integer orderQuantity,
        Integer remainingQuantity,
        Instant orderTime,
        OrderExecutionType orderExecutionType,
        Long notionalValue,
        Long initialMargin,
        Double maintenanceMarginRate,
        Long liquidationPrice,
        OrderOrigin origin,
        Long originId
) {
    public static StockServerOrderResponseMessage of(
            Long orderId, String username, String stockCode, OrderType orderType,
            LeverageRatio leverageRatio, Integer orderPrice, Integer orderQuantity,
            Integer remainingQuantity, Instant orderTime, OrderExecutionType orderExecutionType,
            OrderOrigin origin, Long originId
    ) {
        LeverageMetrics metrics = LeverageMetrics.of(leverageRatio, orderPrice, orderQuantity);

        return new StockServerOrderResponseMessage(
                orderId, username, stockCode, orderType, leverageRatio,
                orderPrice, orderQuantity, remainingQuantity, orderTime, orderExecutionType,
                metrics.notionalValue(), metrics.initialMargin(),
                metrics.maintenanceMarginRate(), metrics.liquidationPrice(),
                origin, originId
        );
    }

    /** DB 주문으로 응답 캐시 항목 만들기 (캐시 재구성용) */
    public static StockServerOrderResponseMessage fromEntity(arile.toy.stocksystem.stockserver.order.entity.OrderEntity entity) {
        return of(entity.getOrderId(), entity.getUsername(), entity.getStockCode(), entity.getOrderType(),
                entity.getLeverageRatio(), entity.getOrderPrice(), entity.getOrderQuantity(), entity.getRemainingQuantity(),
                entity.getOrderTime(), entity.getOrderExecutionType(), entity.getOrigin(), entity.getOriginId());
    }
}
