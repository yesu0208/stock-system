package arile.toy.stocksystem.stockserver.autocancel.service;

import arile.toy.stocksystem.stockserver.autocancel.dto.AutoCancelErrorCode;
import arile.toy.stocksystem.stockserver.autocancel.entity.AutoCancelEntity;
import arile.toy.stocksystem.stockserver.autocancel.event.AutoCancelRequestEvent;
import arile.toy.stocksystem.stockserver.autocancel.event.AutoCancelResponseEvent;
import arile.toy.stocksystem.stockserver.autocancel.event.publisher.AutoCancelResponseEventPublisher;
import arile.toy.stocksystem.stockserver.autocancel.repository.AutoCancelRepository;
import arile.toy.stocksystem.stockserver.autoorder.dto.AutoOrderQueueRegistry;
import arile.toy.stocksystem.stockserver.autoorder.dto.AutoOrderType;
import arile.toy.stocksystem.stockserver.autoorder.dto.UpdateAutoOrderStatusResult;
import arile.toy.stocksystem.stockserver.autoorder.entity.AutoOrderEntity;
import arile.toy.stocksystem.stockserver.autoorder.repository.StockServerAutoOrderResponseRepository;
import arile.toy.stocksystem.stockserver.autoorder.service.AutoOrderService;
import arile.toy.stocksystem.stockserver.order.dto.LeverageRatio;
import arile.toy.stocksystem.stockserver.order.service.ReserveAmountCalculator;
import arile.toy.stocksystem.stockserver.common.tx.AfterCommit;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandRecorder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class AutoCancelService {

    private final AutoOrderService autoOrderService;
    private final AutoCancelRepository autoCancelRepository;
    private final AutoOrderQueueRegistry autoOrderQueueRegistry;
    private final AutoCancelResponseEventPublisher autoCancelResponseEventPublisher;
    private final StockServerAutoOrderResponseRepository stockServerAutoOrderResponseRepository;
    private final AccountCommandRecorder accountCommandRecorder;   // 환불은 outbox 로
    private final ReserveAmountCalculator reserveAmountCalculator;

    @Transactional
    public void registerAutoCancel(AutoCancelRequestEvent request) {

        // 요청자가 자동 주문 소유자가 아니거나 종목코드가 다르면 취소하지 않음 (타인 자동 주문 취소 방지)
        // 취소 응답은 자동 주문 소유자 채널로 발행되므로, 거부 시에는 응답을 보내지 않고 로그만 남김
        var ownedResult = autoOrderService.updateAutoOrderStatusByUserCancel(
                request.autoOrderId(), request.username(), request.stockCode());

        if (ownedResult.isEmpty()) {
            log.warn("Auto cancel rejected: not the auto order owner or stock code mismatch. autoOrderId={}, requester={}, stockCode={}",
                    request.autoOrderId(), request.username(), request.stockCode());
            return;
        }

        UpdateAutoOrderStatusResult result = ownedResult.get();
        var autoOrderEntity = result.autoOrderEntity();

        switch (result.previousStatus()) {
            case CANCELED -> autoCancelResponseEventPublisher.publish(
                    AutoCancelResponseEvent.of(autoOrderEntity, false, AutoCancelErrorCode.ALREADY_CANCELLED));

            case TRIGGERED -> autoCancelResponseEventPublisher.publish(
                    AutoCancelResponseEvent.of(autoOrderEntity,false, AutoCancelErrorCode.ALREADY_TRIGGERED));

            default -> {

                try {
                    cancelInternal(autoOrderEntity);

                } catch (Exception e) {

                    log.error("Auto cancel failed. autoOrderId={}",
                            autoOrderEntity.getAutoOrderId(), e);

                    autoCancelResponseEventPublisher.publish(
                            AutoCancelResponseEvent.of(autoOrderEntity, false, AutoCancelErrorCode.INTERNAL_ERROR));

                    // 예외를 삼키면 트랜잭션이 커밋되어, 환불되지 않은 자동주문이 CANCELED로 남고 재시도도 불가능해짐
                    // → 다시 던져 롤백(ACTIVE 유지)하고 컨슈머 재시도로 넘김
                    throw e;
                }
            }
        }
    }

    @Transactional
    public void forceAutoCancel(Long autoOrderId) {

        UpdateAutoOrderStatusResult result = autoOrderService.updateAutoOrderStatusByCancel(autoOrderId);

        if (!result.previousStatus().isOpen()) {
            return;
        }

        var autoOrderEntity = result.autoOrderEntity();

        // 예외를 삼키지 않음 (환불은 outbox 기록 → 실패는 DB 오류뿐, 롤백돼야 ACTIVE 로 남음)
        cancelInternal(autoOrderEntity);
    }

    /**
     * 같은 트랜잭션: 취소 기록 → 환불 명령 outbox 기록 / 커밋된 뒤: 메모리 대기열 제거 → 취소 결과 응답
     * (트랜잭션 안에서 HTTP 로 환불하면 자동주문 행 잠금을 HTTP 응답까지 쥐어, 같은 자동주문을 발동하려는 시세 스레드가 멈춘다)
     */
    private void cancelInternal(AutoOrderEntity autoOrderEntity) {

        autoCancelRepository.save(
                AutoCancelEntity.of(autoOrderEntity.getAutoOrderId())
        );

        recordRefund(autoOrderEntity);

        AfterCommit.run("auto order cancel " + autoOrderEntity.getAutoOrderId(), () -> {
            // 취소는 이미 커밋됨: 대기열 제거가 실패해도 성공 응답은 보냄 (발동 시 상태가 CANCELED 라 주문되지 않음)
            try {
                autoOrderQueueRegistry.autoOrderCancel(
                        autoOrderEntity.getAutoOrderId(),
                        autoOrderEntity.getStockCode()
                );
            } catch (Exception e) {
                log.error("Auto order queue remove failed after cancel commit. autoOrderId={}",
                        autoOrderEntity.getAutoOrderId(), e);
            }
            publishSuccess(autoOrderEntity);
        });
    }

    // HTTP 환불 대신 outbox 기록 (requestId = 자동주문별 고정)
    private void recordRefund(AutoOrderEntity autoOrderEntity) {

        LeverageRatio leverageRatio = autoOrderEntity.getLeverageRatio();
        String requestId = "auto:" + autoOrderEntity.getAutoOrderId() + ":cancel-refund";

        if (autoOrderEntity.getAutoOrderType() == AutoOrderType.BUY) {

            long orderAmount = (long) autoOrderEntity.getOrderPrice() * autoOrderEntity.getOrderQuantity();
            long refundAmount = reserveAmountCalculator.calculateReserveAmount(leverageRatio, orderAmount);

            accountCommandRecorder.recordRefundCash(requestId, autoOrderEntity.getUsername(), refundAmount,
                    autoOrderEntity.getOrderTime());

        } else {

            accountCommandRecorder.recordRefundStock(requestId, autoOrderEntity.getUsername(),
                    autoOrderEntity.getStockCode(), leverageRatio, autoOrderEntity.getOrderQuantity(),
                    autoOrderEntity.getOrderTime());
        }
    }

    private void publishSuccess(AutoOrderEntity autoOrderEntity) {

        AutoCancelResponseEvent event = AutoCancelResponseEvent.of(autoOrderEntity, true, null);

        // 환불 이후 단계이므로 Redis 응답 삭제 실패로 트랜잭션이 롤백되지 않도록 예외를 삼킴
        try {
            stockServerAutoOrderResponseRepository.delete(event.username(), event.autoOrderId());
        } catch (Exception e) {
            log.warn("Auto order response delete failed after cancel. autoOrderId={}", event.autoOrderId(), e);
        }

        autoCancelResponseEventPublisher.publish(event);
    }
}
