package arile.toy.stocksystem.accountserver.batch.entity;

/** 장 마감 뒤 배치 단계 (이 순서로 실행) */
public enum BatchStep {
    SETTLE,     // 예약 정리·대사 (stock-server AfterMarketCloseJob → /internal/accounts/settle-all)
    LEVERAGE,   // 레버리지 이자·마진콜·청산 (DailyLeverageBatchScheduler)
    RANK        // 수익률·등급 (DailyRankBatchScheduler)
}
