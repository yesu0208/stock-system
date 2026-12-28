package arile.toy.stocksystem.accountserver.useraccount.dto;

/**
 * @param requestId  요청 고유 ID (없으면 기존처럼 멱등 처리 없이 실행)
 * @param reservedAt 환불할 예약이 잡힌 시각(epoch ms, 환불에서만 사용)
 */
public record ReserveLeverageStockRequest(
        String stockCode,
        String leverageRatio,
        int quantity,
        String requestId,
        Long reservedAt
) {
    public ReserveLeverageStockRequest(String stockCode, String leverageRatio, int quantity, String requestId) {
        this(stockCode, leverageRatio, quantity, requestId, null);
    }
}
