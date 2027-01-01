package arile.toy.stocksystem.bffserver.leverage.liquidation.dto;

import java.time.Instant;

// account-server LiquidationHistoryItem 과 같은 모양
public record LiquidationHistoryItem(
        Long liquidationId,
        String stockCode,
        String leverageRatio,
        Integer liquidatedQuantity,
        Long settlementPrice,
        Long proceeds,
        Long repaidLoanAmount,
        Long shortfall,
        Instant liquidatedAt
) {
}
