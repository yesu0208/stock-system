package arile.toy.stocksystem.bffserver.leverage.liquidation.dto;

import java.util.List;

public record LiquidationHistoryResponse(
        List<LiquidationHistoryItem> items,
        boolean hasNext
) {
}
