package arile.toy.stocksystem.stockserver.useraccount.outbox;

import arile.toy.stocksystem.stockserver.order.dto.LeverageRatio;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * 환불·무효화 명령 기록기
 *
 * - 환불(record*): 호출한 쪽 트랜잭션에 함께 묶임(REQUIRED) → 취소 상태 변경과 환불 명령이 같이 커밋되거나 같이 롤백
 * - 무효화(recordVoid*): 별도 트랜잭션(REQUIRES_NEW) → 호출한 쪽이 롤백돼도 '결과를 모르는 예약'의 무효화는 반드시 남김
 * - 같은 requestId 가 이미 기록돼 있으면 다시 기록하지 않음 (메시지 재처리 대비)
 * - reservedAt: 되돌릴 예약이 잡힌 시각. account-server 는 이 시각이 마지막 장 마감 정산보다 이전이면
 *   (정산이 이미 풀었으므로) 잔고를 건드리지 않는다 → 늦게 도착한 환불이 오늘 새로 잡힌 다른 예약을 풀지 않음
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AccountCommandRecorder {

    private final AccountCommandOutboxRepository repository;

    @Transactional
    public void recordRefundCash(String requestId, String username, long amount, Instant reservedAt) {
        if (amount <= 0) {
            return;
        }
        save(AccountCommandOutboxEntity.of(requestId, AccountCommandType.REFUND_CASH, username, null, null, amount, null,
                reservedAt));
    }

    /** 현물이면 REFUND_STOCK, 레버리지면 REFUND_LEVERAGE_STOCK */
    @Transactional
    public void recordRefundStock(String requestId, String username, String stockCode, LeverageRatio leverageRatio,
                                  int quantity, Instant reservedAt) {
        if (quantity <= 0) {
            return;
        }
        LeverageRatio ratio = leverageRatio == null ? LeverageRatio.SPOT : leverageRatio;
        AccountCommandType type = ratio.isSpot() ? AccountCommandType.REFUND_STOCK : AccountCommandType.REFUND_LEVERAGE_STOCK;
        save(AccountCommandOutboxEntity.of(requestId, type, username, stockCode,
                ratio.isSpot() ? null : ratio.name(), null, quantity, reservedAt));
    }

    /**
     * 등록 실패 보상 환불용: 호출한 쪽 트랜잭션과 상관없이 바로 커밋(REQUIRES_NEW).
     * 바깥 트랜잭션이 롤백되거나, 트랜잭션 완료 콜백(afterCompletion) 안에서 불려도 환불 명령이 남아야 하기 때문.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordRefundCashIndependently(String requestId, String username, long amount, Instant reservedAt) {
        recordRefundCash(requestId, username, amount, reservedAt);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordRefundStockIndependently(String requestId, String username, String stockCode,
                                              LeverageRatio leverageRatio, int quantity, Instant reservedAt) {
        recordRefundStock(requestId, username, stockCode, leverageRatio, quantity, reservedAt);
    }

    /** @param reservedAt 예약을 시도한 시각 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordVoidCash(String reserveRequestId, String username, long amount, Instant reservedAt) {
        save(AccountCommandOutboxEntity.of(voidId(reserveRequestId), AccountCommandType.VOID_CASH, username,
                null, null, amount, null, reservedAt));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordVoidStock(String reserveRequestId, String username, String stockCode, LeverageRatio leverageRatio,
                                int quantity, Instant reservedAt) {
        LeverageRatio ratio = leverageRatio == null ? LeverageRatio.SPOT : leverageRatio;
        AccountCommandType type = ratio.isSpot() ? AccountCommandType.VOID_STOCK : AccountCommandType.VOID_LEVERAGE_STOCK;
        save(AccountCommandOutboxEntity.of(voidId(reserveRequestId), type, username, stockCode,
                ratio.isSpot() ? null : ratio.name(), null, quantity, reservedAt));
    }

    // ---------------------------------------------------------------- 예약 시각 없는 버전 (호출부를 옮기는 동안만 유지)

    /** @deprecated reservedAt 을 넘기는 버전을 쓴다. 남은 호출부를 옮긴 뒤 삭제 */
    @Deprecated
    @Transactional
    public void recordRefundCash(String requestId, String username, long amount) {
        recordRefundCash(requestId, username, amount, null);
    }

    /** @deprecated reservedAt 을 넘기는 버전을 쓴다. 남은 호출부를 옮긴 뒤 삭제 */
    @Deprecated
    @Transactional
    public void recordRefundStock(String requestId, String username, String stockCode, LeverageRatio leverageRatio, int quantity) {
        recordRefundStock(requestId, username, stockCode, leverageRatio, quantity, null);
    }

    /** @deprecated reservedAt 을 넘기는 버전을 쓴다. 남은 호출부를 옮긴 뒤 삭제 */
    @Deprecated
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordRefundCashIndependently(String requestId, String username, long amount) {
        recordRefundCash(requestId, username, amount, null);
    }

    /** @deprecated reservedAt 을 넘기는 버전을 쓴다. 남은 호출부를 옮긴 뒤 삭제 */
    @Deprecated
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordRefundStockIndependently(String requestId, String username, String stockCode,
                                              LeverageRatio leverageRatio, int quantity) {
        recordRefundStock(requestId, username, stockCode, leverageRatio, quantity, null);
    }

    /** @deprecated reservedAt 을 넘기는 버전을 쓴다. 남은 호출부를 옮긴 뒤 삭제 */
    @Deprecated
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordVoidCash(String reserveRequestId, String username, long amount) {
        recordVoidCash(reserveRequestId, username, amount, null);
    }

    /** @deprecated reservedAt 을 넘기는 버전을 쓴다. 남은 호출부를 옮긴 뒤 삭제 */
    @Deprecated
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordVoidStock(String reserveRequestId, String username, String stockCode, LeverageRatio leverageRatio,
                                int quantity) {
        recordVoidStock(reserveRequestId, username, stockCode, leverageRatio, quantity, null);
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
