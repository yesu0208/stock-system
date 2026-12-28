package arile.toy.stocksystem.stockserver.useraccount.outbox;

public enum AccountCommandStatus {
    PENDING,
    DONE,
    /** 재시도 한도를 넘김: 수동 확인 필요 (알림 대상) */
    FAILED
}
