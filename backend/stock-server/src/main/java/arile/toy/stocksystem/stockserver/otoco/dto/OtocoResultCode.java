package arile.toy.stocksystem.stockserver.otoco.dto;

import arile.toy.stocksystem.stockserver.order.dto.OrderErrorCode;

public enum OtocoResultCode {
    INSUFFICIENT_BALANCE,
    INTERNAL_ERROR,
    INVALID_TP_PRICE,
    INVALID_SL_PRICE,
    ENTRY_TRIGGERED,
    ENTRY_PARTIALLY_FILLED,
    ENTRY_FILLED,
    ENTRY_FAILED,
    ENTRY_CANCELED,
    TP_TRIGGERED,
    SL_TRIGGERED,
    MARKET_CLOSED,
    // 등록 사전 점검 거절 사유 (OrderErrorCode 와 같은 이름)
    INVALID_TICK_SIZE,
    PRICE_OUT_OF_RANGE,
    QUANTITY_LIMIT_EXCEEDED,
    AMOUNT_LIMIT_EXCEEDED,
    TRADING_HALTED;

    /** 사전 점검 거절 사유 → 이 결과 코드 (같은 이름이 없으면 INTERNAL_ERROR) */
    public static OtocoResultCode fromOrderError(OrderErrorCode code) {
        try {
            return valueOf(code.name());
        } catch (IllegalArgumentException e) {
            return INTERNAL_ERROR;
        }
    }
}
