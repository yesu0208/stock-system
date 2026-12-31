package arile.toy.stocksystem.stockserver.trailingstop.dto;

import arile.toy.stocksystem.stockserver.order.dto.OrderErrorCode;

public enum TrailingStopResultCode {
    INSUFFICIENT_BALANCE,
    INSUFFICIENT_STOCK,
    INTERNAL_ERROR,
    TRIGGERED,
    TRAILING_UPDATED,
    MARKET_CLOSED,
    // 등록 사전 점검 거절 사유 (OrderErrorCode 와 같은 이름)
    INVALID_TICK_SIZE,
    PRICE_OUT_OF_RANGE,
    QUANTITY_LIMIT_EXCEEDED,
    AMOUNT_LIMIT_EXCEEDED,
    TRADING_HALTED,
    PRICE_UNAVAILABLE;

    /** 사전 점검 거절 사유 → 이 결과 코드 (같은 이름이 없으면 INTERNAL_ERROR) */
    public static TrailingStopResultCode fromOrderError(OrderErrorCode code) {
        try {
            return valueOf(code.name());
        } catch (IllegalArgumentException e) {
            return INTERNAL_ERROR;
        }
    }
}
