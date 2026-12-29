package arile.toy.stocksystem.stockserver.autoorder.dto;

import arile.toy.stocksystem.stockserver.order.dto.LeverageRatio;

import java.time.Instant;

public record StockServerAutoOrderResponseMessage(
        Long autoOrderId,
        String username,
        String stockCode,
        AutoOrderType autoOrderType,
        LeverageRatio leverageRatio,
        Integer triggerPrice,
        Integer orderPrice,
        Integer orderQuantity,
        Instant orderTime
) {
    /** DB 자동주문으로 응답 캐시 항목 만들기 (캐시 재구성용) */
    public static StockServerAutoOrderResponseMessage fromEntity(
            arile.toy.stocksystem.stockserver.autoorder.entity.AutoOrderEntity entity) {
        return new StockServerAutoOrderResponseMessage(entity.getAutoOrderId(), entity.getUsername(), entity.getStockCode(),
                entity.getAutoOrderType(), entity.getLeverageRatio(), entity.getTriggerPrice(), entity.getOrderPrice(),
                entity.getOrderQuantity(), entity.getOrderTime());
    }
}
