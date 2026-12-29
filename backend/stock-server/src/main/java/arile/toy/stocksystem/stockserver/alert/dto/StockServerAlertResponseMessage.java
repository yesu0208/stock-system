package arile.toy.stocksystem.stockserver.alert.dto;

import java.time.Instant;

public record StockServerAlertResponseMessage(
        Long alertId,
        String username,
        String stockCode,
        AlertDirection direction,
        Integer triggerPrice,
        Instant registeredTime
) {
    public static StockServerAlertResponseMessage of(
            Long alertId,
            String username,
            String stockCode,
            AlertDirection direction,
            Integer triggerPrice,
            Instant registeredTime
    ) {
        return new StockServerAlertResponseMessage(alertId, username, stockCode, direction, triggerPrice, registeredTime);
    }

    /** DB 알림으로 응답 캐시 항목 만들기 (캐시 재구성용) */
    public static StockServerAlertResponseMessage fromEntity(arile.toy.stocksystem.stockserver.alert.entity.AlertEntity entity) {
        return of(entity.getAlertId(), entity.getUsername(), entity.getStockCode(), entity.getDirection(),
                entity.getTriggerPrice(), entity.getRegisteredTime());
    }
}
