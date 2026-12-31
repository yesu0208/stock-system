package arile.toy.stocksystem.bffserver.otoco.dto;

public enum OtocoResultCode {
    INSUFFICIENT_BALANCE("[OTOCO 거절] 잔액이 부족하여 등록에 실패했습니다."),
    INTERNAL_ERROR("[OTOCO 거절] 일시적인 오류가 발생했습니다. 잠시 후 다시 시도해주세요."),
    INVALID_TP_PRICE("[OTOCO 거절] 익절가는 진입가보다 높아야 합니다."),
    INVALID_SL_PRICE("[OTOCO 거절] 손절가는 진입가보다 낮아야 합니다."),
    ENTRY_TRIGGERED("진입 조건이 충족되어 주문이 접수되었습니다."),
    ENTRY_PARTIALLY_FILLED("진입 주문이 부분체결되었습니다."),
    ENTRY_FILLED("진입 주문이 체결되어 TP/SL 감시를 시작합니다."),
    ENTRY_FAILED("[OTOCO 거절] 진입 처리 중 오류가 발생했습니다."),
    ENTRY_CANCELED("진입 주문이 취소되어 OTOCO 주문이 종료되었습니다."),
    TP_TRIGGERED("익절(TP) 조건이 충족되어 청산되었습니다."),
    SL_TRIGGERED("손절(SL) 조건이 충족되어 청산되었습니다."),
    MARKET_CLOSED("[OTOCO 거절] 장이 마감되어 등록되지 않았습니다."),
    // stock-server 등록 사전 점검 거절 사유
    INVALID_TICK_SIZE("[OTOCO 거절] 호가 단위에 맞지 않는 가격입니다."),
    PRICE_OUT_OF_RANGE("[OTOCO 거절] 가격이 오늘의 가격제한폭(기준가 ±30%)을 벗어났습니다."),
    QUANTITY_LIMIT_EXCEEDED("[OTOCO 거절] 1회 주문 수량 한도를 넘었습니다."),
    AMOUNT_LIMIT_EXCEEDED("[OTOCO 거절] 1회 주문 금액 한도를 넘었습니다."),
    TRADING_HALTED("[OTOCO 거절] 지금은 이 종목의 거래가 중단되어 등록할 수 없습니다.");

    private final String userMessage;

    OtocoResultCode(String userMessage) {
        this.userMessage = userMessage;
    }

    public String userMessage() {
        return userMessage;
    }
}
