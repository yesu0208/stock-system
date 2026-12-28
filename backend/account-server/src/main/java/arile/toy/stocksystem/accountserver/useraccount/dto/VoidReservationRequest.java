package arile.toy.stocksystem.accountserver.useraccount.dto;

/**
 * 결과를 모르는 예약의 무효화 요청
 *
 * @param requestId     무효화할 예약 요청의 requestId
 * @param type          CASH / STOCK / LEVERAGE_STOCK
 * @param amount        현금 예약 금액 (CASH)
 * @param stockCode     종목코드 (STOCK, LEVERAGE_STOCK)
 * @param quantity      수량 (STOCK, LEVERAGE_STOCK)
 * @param leverageRatio 레버리지 배율 이름 (LEVERAGE_STOCK)
 * @param reservedAt    예약을 시도한 시각(epoch ms, 선택). 마지막 정산보다 이전이면 잔고는 건드리지 않고 표시만
 */
public record VoidReservationRequest(
        String requestId,
        ReservationType type,
        Long amount,          // 유형에 따라 없는 값이 있으므로 래퍼 타입 (Jackson 3 은 기본으로 primitive 의 null 을 거부)
        String stockCode,
        Integer quantity,
        String leverageRatio,
        Long reservedAt
) {
    public long amountOrZero() {
        return amount == null ? 0L : amount;
    }

    public int quantityOrZero() {
        return quantity == null ? 0 : quantity;
    }

    public enum ReservationType {
        CASH, STOCK, LEVERAGE_STOCK
    }
}
