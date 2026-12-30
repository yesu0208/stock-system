package arile.toy.stocksystem.bffserver.trailingstop.dto;

public enum TrailingStopResultCode {
    INSUFFICIENT_BALANCE("[트레일링 스탑 거절] 잔액이 부족하여 등록에 실패했습니다."),
    INSUFFICIENT_STOCK("[트레일링 스탑 거절] 보유 주식이 부족하여 등록에 실패했습니다."),
    INTERNAL_ERROR("[트레일링 스탑 거절] 일시적인 오류가 발생했습니다. 잠시 후 다시 시도해주세요."),
    TRIGGERED("트레일링 스탑이 발동되었습니다."),
    TRAILING_UPDATED("트레일링 스탑 기준가가 갱신되었습니다."),
    MARKET_CLOSED("[트레일링 스탑 거절] 장이 마감되어 등록되지 않았습니다."),
    // stock-server 등록 사전 점검 거절 사유
    INVALID_TICK_SIZE("[트레일링 스탑 거절] 호가 단위에 맞지 않는 가격입니다."),
    PRICE_OUT_OF_RANGE("[트레일링 스탑 거절] 가격이 오늘의 가격제한폭(기준가 ±30%)을 벗어났습니다."),
    QUANTITY_LIMIT_EXCEEDED("[트레일링 스탑 거절] 1회 주문 수량 한도를 넘었습니다."),
    AMOUNT_LIMIT_EXCEEDED("[트레일링 스탑 거절] 1회 주문 금액 한도를 넘었습니다."),
    TRADING_HALTED("[트레일링 스탑 거절] 지금은 이 종목의 거래가 중단되어 등록할 수 없습니다."),
    PRICE_UNAVAILABLE("[트레일링 스탑 거절] 아직 현재가를 받지 못했습니다. 잠시 후 다시 시도해주세요.");

    private final String userMessage;

    TrailingStopResultCode(String userMessage) {
        this.userMessage = userMessage;
    }

    public String userMessage() {
        return userMessage;
    }
}
