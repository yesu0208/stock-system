package arile.toy.stocksystem.accountserver.ledger.entity;

/** 현금 원장 기록 종류 */
public enum LedgerRefType {
    /** 계좌 개설 시 지급한 초기 자금 */
    INITIAL,
    /** 체결 대금 (매수 −, 매도 +. 레버리지 매수는 증거금 −, 매도는 대금 − 상환 대출금 +) */
    TRADE,
    /** 위탁 수수료 (−) */
    FEE,
    /** 매도 거래세 (−) */
    TAX,
    /** 신용(레버리지) 이자 (−) */
    INTEREST,
    /** 강제 청산 대금 − 대출 상환 (±) */
    LIQUIDATION,
    /** 계좌 초기화: 초기 자금 − 초기화 직전 잔고 (±) */
    RESET,
    /** 액면분할·병합 단주 대금 (+), 수량이 0 이 된 레버리지 포지션의 대출 상환 포함 (±) */
    CORPORATE_ACTION,
    /** 현금 배당 (+, 원천징수 세금은 TAX 로 −) */
    DIVIDEND
}
