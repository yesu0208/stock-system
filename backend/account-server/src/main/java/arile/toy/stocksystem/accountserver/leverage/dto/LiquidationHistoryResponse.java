package arile.toy.stocksystem.accountserver.leverage.dto;

import java.util.List;

public record LiquidationHistoryResponse(
        List<LiquidationHistoryItem> items,
        boolean hasNext
) {
}
