package arile.toy.stocksystem.bffserver.autoorder.dto;

public enum AutoOrderResultCode {
    INSUFFICIENT_BALANCE("[자동 주문 거절] 잔액이 부족하여 자동 주문에 실패했습니다."),
    INSUFFICIENT_STOCK("[자동 주문 거절] 보유 주식이 부족하여 자동 주문에 실패했습니다."),
    INTERNAL_ERROR("[자동 주문 거절] 일시적인 오류가 발생했습니다. 잠시 후 다시 시도해주세요."),
    TRIGGER_FAILED("[자동 주문 발동 실패] 발동 조건에 도달했지만 주문 접수 중 오류가 발생해 자동 주문이 취소되었습니다. 예약된 금액·주식은 반환됩니다."),
    TRIGGERED("주문 triggered."),
    MARKET_CLOSED("[자동 주문 거절] 장이 마감되어 자동 주문이 등록되지 않았습니다."),
    // stock-server 등록 사전 점검 거절 사유
    INVALID_TICK_SIZE("[자동 주문 거절] 호가 단위에 맞지 않는 가격입니다."),
    PRICE_OUT_OF_RANGE("[자동 주문 거절] 가격이 오늘의 가격제한폭(기준가 ±30%)을 벗어났습니다."),
    QUANTITY_LIMIT_EXCEEDED("[자동 주문 거절] 1회 주문 수량 한도를 넘었습니다."),
    AMOUNT_LIMIT_EXCEEDED("[자동 주문 거절] 1회 주문 금액 한도를 넘었습니다."),
    TRADING_HALTED("[자동 주문 거절] 지금은 이 종목의 거래가 중단되어 등록할 수 없습니다.");
    private final String userMessage;

    AutoOrderResultCode(String userMessage) {
        this.userMessage = userMessage;
    }

    public String userMessage() {
        return userMessage;
    }
}
