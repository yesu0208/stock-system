package arile.toy.stocksystem.stockserver.otoco.exception;

/**
 * OTOCO 청산 주문의 주식 예약이 아직 안 됨 → 다음 틱에 다시 시도
 * (진입 체결이 account-server 에 반영되기 전에 TP/SL 에 닿은 경우)
 */
public class OtocoExitRetryException extends RuntimeException {
    public OtocoExitRetryException(Long otocoId) {
        super("Otoco exit will be retried. otocoId=" + otocoId);
    }
}
