package arile.toy.stocksystem.accountserver.useraccount.repository;

public interface AccountBalanceCommand {
    boolean reserveCash(String username, long amount);
    boolean refundReservedCash(String username, long amount);
    boolean reserveStock(String username, String stockCode, int quantity);
    boolean refundReservedStock(String username, String stockCode, int quantity);

    /** 레버리지 매수 체결 정산: 예약분(reservedCash)에서 reservedDecrease만큼 해제하고, availableIncrease만큼 availableCash로 반환 */
    boolean settleLeverageBuy(String username, long reservedDecrease, long availableIncrease);

    /** 레버리지 매도 체결 대금을 availableCash에 직접 반영 (매도는 사전에 현금을 예약하지 않으므로 reservedCash는 건드리지 않음) */
    boolean creditAvailableCash(String username, long amount);

    /**
     * availableCash에서 amount만큼 무조건 차감한다 (잔액 부족 여부와 무관하게 음수로 내려갈 수 있음).
     * 신용이자처럼 "잔액이 부족해도 반드시 청구되어야 하는" 차감에 사용한다.
     * reserveCash와 달리 잔액 검증 후 실패 반환하는 방식이 아니다.
     */
    boolean debitAvailableCash(String username, long amount);

    /**
     * 같은 작업은 한 번만 반영하는 버전.
     * DB 트랜잭션 안에서 실행되는 Redis 반영(체결·이자·청산)은 DB 커밋이 실패해 재시도되면 두 번 반영될 수 있으므로,
     * 반영 표시 키(appliedKey, {@link arile.toy.stocksystem.accountserver.trade.AppliedTradeKey})를 함께 넘긴다.
     * 이미 반영된 키면 아무것도 하지 않고 true 를 반환한다.
     */
    boolean settleLeverageBuy(String username, long reservedDecrease, long availableIncrease, String appliedKey);

    /** {@link #creditAvailableCash(String, long)} 의 한 번만 반영 버전 */
    boolean creditAvailableCash(String username, long amount, String appliedKey);

    /** {@link #debitAvailableCash(String, long)} 의 한 번만 반영 버전 */
    boolean debitAvailableCash(String username, long amount, String appliedKey);
}
