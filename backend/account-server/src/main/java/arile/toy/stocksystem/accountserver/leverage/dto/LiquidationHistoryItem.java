package arile.toy.stocksystem.accountserver.leverage.dto;

import arile.toy.stocksystem.accountserver.leverage.entity.LeverageLiquidationEntity;

import java.time.Instant;

public record LiquidationHistoryItem(
        Long liquidationId,
        String stockCode,
        LeverageRatio leverageRatio,
        Integer liquidatedQuantity,
        Long settlementPrice,
        Long proceeds,          // 청산 대금 (수량 × 정산가)
        Long repaidLoanAmount,  // 상환한 대출금
        Long shortfall,         // 대금으로 대출금·수수료·세금을 다 갚지 못해 현금에서 뺀 금액 (없으면 0)
        Instant liquidatedAt
) {
    public static LiquidationHistoryItem fromEntity(LeverageLiquidationEntity entity) {
        return new LiquidationHistoryItem(
                entity.getLiquidationId(), entity.getStockCode(), entity.getLeverageRatio(),
                entity.getLiquidatedQuantity(), entity.getSettlementPrice(), entity.getProceeds(),
                entity.getRepaidLoanAmount(), entity.getShortfall(), entity.getLiquidatedAt()
        );
    }
}
