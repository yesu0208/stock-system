package arile.toy.stocksystem.stockserver.useraccount.outbox;

/** account-server 로 보낼 명령 종류 */
public enum AccountCommandType {
    REFUND_CASH,
    REFUND_STOCK,
    REFUND_LEVERAGE_STOCK,
    /** 결과를 모르는 예약(타임아웃 반복)의 무효화 */
    VOID_CASH,
    VOID_STOCK,
    VOID_LEVERAGE_STOCK
}
