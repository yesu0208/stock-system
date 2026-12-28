package arile.toy.stocksystem.stockserver.useraccount.outbox;

import arile.toy.stocksystem.stockserver.order.dto.LeverageRatio;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 환불·무효화 명령 기록기
 *
 * - 환불(record*): 호출한 쪽 트랜잭션에 함께 묶임(REQUIRED) → 취소 상태 변경과 환불 명령이 같이 커밋되거나 같이 롤백
 * - 무효화(recordVoid*): 별도 트랜잭션(REQUIRES_NEW) → 호출한 쪽이 롤백돼도 '결과를 모르는 예약'의 무효화는 반드시 남김
 * - 같은 requestId 가 이미 기록돼 있으면 다시 기록하지 않음 (메시지 재처리 대비)
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AccountCommandRecorder {

    private final AccountCommandOutboxRepository repository;

    @Transactional
    public void recordRefundCash(String requestId, String username, long amount) {
        if (amount <= 0) {
            return;
        }
        save(AccountCommandOutboxEntity.of(requestId, AccountCommandType.REFUND_CASH, username, null, null, amount, null));
    }

    /** 현물이면 REFUND_STOCK, 레버리지면 REFUND_LEVERAGE_STOCK */
    @Transactional
    public void recordRefundStock(String requestId, String username, String stockCode, LeverageRatio leverageRatio, int quantity) {
        if (quantity <= 0) {
            return;
        }
        LeverageRatio ratio = leverageRatio == null ? LeverageRatio.SPOT : leverageRatio;
        AccountCommandType type = ratio.isSpot() ? AccountCommandType.REFUND_STOCK : AccountCommandType.REFUND_LEVERAGE_STOCK;
        save(AccountCommandOutboxEntity.of(requestId, type, username, stockCode,
                ratio.isSpot() ? null : ratio.name(), null, quantity));
    }

    /**
     * 등록 실패 보상 환불용: 호출한 쪽 트랜잭션과 상관없이 바로 커밋(REQUIRES_NEW).
     * 바깥 트랜잭션이 롤백되거나, 트랜잭션 완료 콜백(afterCompletion) 안에서 불려도 환불 명령이 남아야 하기 때문.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordRefundCashIndependently(String requestId, String username, long amount) {
        recordRefundCash(requestId, username, amount);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordRefundStockIndependently(String requestId, String username, String stockCode,
                                              LeverageRatio leverageRatio, int quantity) {
        recordRefundStock(requestId, username, stockCode, leverageRatio, quantity);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordVoidCash(String reserveRequestId, String username, long amount) {
        save(AccountCommandOutboxEntity.of(voidId(reserveRequestId), AccountCommandType.VOID_CASH, username,
                null, null, amount, null));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordVoidStock(String reserveRequestId, String username, String stockCode, LeverageRatio leverageRatio,
                                int quantity) {
        LeverageRatio ratio = leverageRatio == null ? LeverageRatio.SPOT : leverageRatio;
        AccountCommandType type = ratio.isSpot() ? AccountCommandType.VOID_STOCK : AccountCommandType.VOID_LEVERAGE_STOCK;
        save(AccountCommandOutboxEntity.of(voidId(reserveRequestId), type, username, stockCode,
                ratio.isSpot() ? null : ratio.name(), null, quantity));
    }

    /**
     * 무효화 명령의 outbox requestId. account-server 에는 원래 예약의 requestId 를 보낸다
     * ({@link AccountCommandOutboxPublisher} 가 ":void" 를 떼고 보냄).
     */
    static String voidId(String reserveRequestId) {
        return reserveRequestId + ":void";
    }

    private void save(AccountCommandOutboxEntity entity) {
        if (repository.existsByRequestId(entity.getRequestId())) {
            log.info("Account command already recorded. requestId={}", entity.getRequestId());
            return;
        }
        repository.save(entity);
    }
}
