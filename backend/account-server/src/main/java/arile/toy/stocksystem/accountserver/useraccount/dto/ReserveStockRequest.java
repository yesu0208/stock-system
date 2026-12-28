package arile.toy.stocksystem.accountserver.useraccount.dto;

/**
 * @param requestId 요청 고유 ID (없으면 멱등 처리 없이 실행)
 */
public record ReserveStockRequest(
        String stockCode,
        int quantity,
        String requestId
) {
}
