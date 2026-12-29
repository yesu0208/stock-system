package arile.toy.stocksystem.accountserver.trade.dto;

/**
 * 체결 1건을 계좌에 반영한 결과 (원장·반영 기록에 남김)
 *
 * @param tradeAmount 체결 대금 (체결가 × 수량)
 * @param fee         위탁 수수료
 * @param tax         거래세 (매수는 0)
 * @param realizedPnl 실현 손익 (매도만: 대금 − 팔린 만큼의 매입원가 − 수수료 − 세금, 매수는 null)
 */
public record TradeSettlement(long tradeAmount, long fee, long tax, Long realizedPnl) {

    public static TradeSettlement buy(long tradeAmount, long fee) {
        return new TradeSettlement(tradeAmount, fee, 0L, null);
    }

    public static TradeSettlement sell(long tradeAmount, long fee, long tax, long soldCostAmount) {
        return new TradeSettlement(tradeAmount, fee, tax, tradeAmount - soldCostAmount - fee - tax);
    }
}
