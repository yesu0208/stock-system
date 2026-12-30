package arile.toy.stocksystem.stockserver.order.dto;

public enum OrderErrorCode {
    INSUFFICIENT_BALANCE,
    INSUFFICIENT_STOCK,
    INTERNAL_ERROR,
    MARKET_CLOSED,
    // 호가 단위·가격제한폭
    INVALID_TICK_SIZE,
    PRICE_OUT_OF_RANGE,
    // 1회 주문 수량·금액 상한 (착오 주문 방지)
    QUANTITY_LIMIT_EXCEEDED,
    AMOUNT_LIMIT_EXCEEDED,
    // 거래 중단·긴급 차단
    TRADING_HALTED,
    // 시장가: 애프터마켓 불가 / 기준가를 몰라 상·하한가를 정할 수 없음
    MARKET_ORDER_NOT_ALLOWED,
    PRICE_UNAVAILABLE
}
