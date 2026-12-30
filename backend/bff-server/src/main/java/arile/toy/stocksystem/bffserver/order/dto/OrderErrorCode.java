package arile.toy.stocksystem.bffserver.order.dto;

public enum OrderErrorCode {

    INSUFFICIENT_BALANCE("[주문 거절] 잔액이 부족하여 주문에 실패했습니다."),
    INSUFFICIENT_STOCK("[주문 거절] 보유 주식이 부족하여 주문에 실패했습니다."),
    INTERNAL_ERROR("[주문 거절] 일시적인 오류가 발생했습니다. 잠시 후 다시 시도해주세요."),
    MARKET_CLOSED("[주문 거절] 장이 마감되어 주문이 처리되지 않았습니다."),
    // stock-server 주문 사전 점검 거절 사유 (stock-server OrderErrorCode 와 같은 이름)
    INVALID_TICK_SIZE("[주문 거절] 호가 단위에 맞지 않는 가격입니다."),
    PRICE_OUT_OF_RANGE("[주문 거절] 주문 가격이 오늘의 가격제한폭(기준가 ±30%)을 벗어났습니다."),
    QUANTITY_LIMIT_EXCEEDED("[주문 거절] 1회 주문 수량 한도를 넘었습니다."),
    AMOUNT_LIMIT_EXCEEDED("[주문 거절] 1회 주문 금액 한도를 넘었습니다."),
    TRADING_HALTED("[주문 거절] 지금은 이 종목의 거래가 중단되어 주문을 받을 수 없습니다."),
    MARKET_ORDER_NOT_ALLOWED("[주문 거절] 애프터마켓에서는 시장가 주문을 할 수 없습니다. 지정가로 주문해 주세요."),
    PRICE_UNAVAILABLE("[주문 거절] 기준가를 확인할 수 없어 시장가 주문을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.");

    private final String userMessage;

    OrderErrorCode(String userMessage) {
        this.userMessage = userMessage;
    }

    public String userMessage() {
        return userMessage;
    }
}
