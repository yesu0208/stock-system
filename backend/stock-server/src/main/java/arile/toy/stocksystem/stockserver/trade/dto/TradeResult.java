package arile.toy.stocksystem.stockserver.trade.dto;

import arile.toy.stocksystem.stockserver.trade.entity.TradeEntity;

/**
 * @param remainingQuantity 체결 후 DB 기준 남은 수량 (매칭 루프가 큐에 다시 넣을 잔량)
 */
public record TradeResult (
    TradeEntity tradeEntity,
    int remainingQuantity
){
    public static TradeResult of(TradeEntity tradeEntity, int remainingQuantity){
        return new TradeResult(tradeEntity, remainingQuantity);
    }

    /** 실제 체결 수량 (DB 잔량으로 줄어들 수 있으므로 요청 수량 대신 이 값을 씀) */
    public int executedQuantity() {
        return tradeEntity.getTradeQuantity();
    }
}
