package arile.toy.stocksystem.accountserver.useraccount.dto;

/**
 * @param requestId  요청 고유 ID (없으면 기존처럼 멱등 처리 없이 실행)
 * @param reservedAt 환불할 예약이 잡힌 시각(epoch ms). 마지막 정산보다 이전이면 환불하지 않음
 */
public record RefundStockRequest(
        String stockCode,
        int quantity,
        String requestId,
        Long reservedAt) {

    public RefundStockRequest(String stockCode, int quantity, String requestId) {
        this(stockCode, quantity, requestId, null);
    }
}
