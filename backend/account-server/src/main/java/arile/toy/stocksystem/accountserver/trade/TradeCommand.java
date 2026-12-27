package arile.toy.stocksystem.accountserver.trade;

public interface TradeCommand {

    /**
     * 매수 체결을 Redis 에 한 번에 반영
     *
     * @param executedQuantity  이번 체결 수량 (매도 가능 수량에 이 수량만 더함, 매도 대기 수량은 유지)
     * @param reservedDecrease  해제할 예약금 (주문가 기준 금액 + 예약 수수료)
     * @param availableIncrease 가용현금으로 돌려줄 금액 (주문가와 체결가 차액 + 수수료 차액)
     * @param appliedKey        반영 표시 키 ({@link AppliedTradeKey#ofTrade}) — 같은 체결은 한 번만 반영
     * @return 반영됐거나 이미 반영된 체결이면 true, 예약 부족이면 false
     */
    boolean applyBuyTrade(
            String username, String stockCode, int totalQuantity,
            long totalAmount, long totalCostAmount,
            int executedQuantity, long reservedDecrease, long availableIncrease,
            String appliedKey
    );

    /**
     * 매도 체결을 Redis 에 한 번에 반영 (대금 반영과 수수료·세금 차감을 하나의 Lua 로)
     *
     * @param netCashCredit 가용현금 증가액 = 체결대금 - 수수료 - 세금
     * @param appliedKey    반영 표시 키 ({@link AppliedTradeKey#ofTrade})
     */
    boolean applySellTrade(
            String username, String stockCode, int totalQuantity,
            long totalAmount, long totalCostAmount, long netCashCredit,
            String appliedKey
    );
}
