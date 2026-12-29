package arile.toy.stocksystem.stockserver.cancel.service;

import arile.toy.stocksystem.stockserver.cancel.dto.CancelErrorCode;
import arile.toy.stocksystem.stockserver.cancel.entity.CancelEntity;
import arile.toy.stocksystem.stockserver.cancel.event.CancelRequestEvent;
import arile.toy.stocksystem.stockserver.cancel.event.CancelResponseEvent;
import arile.toy.stocksystem.stockserver.cancel.event.publisher.CancelResponseEventPublisher;
import arile.toy.stocksystem.stockserver.cancel.repository.CancelRepository;
import arile.toy.stocksystem.stockserver.order.dto.LeverageRatio;
import arile.toy.stocksystem.stockserver.order.dto.OrderQueueRegistry;
import arile.toy.stocksystem.stockserver.order.dto.OrderType;
import arile.toy.stocksystem.stockserver.order.dto.UpdateOrderStatusResult;
import arile.toy.stocksystem.stockserver.order.entity.OrderEntity;
import arile.toy.stocksystem.stockserver.order.repository.StockServerOrderResponseRepository;
import arile.toy.stocksystem.stockserver.order.service.OrderService;
import arile.toy.stocksystem.stockserver.order.service.QueuePositionBroadcastService;
import arile.toy.stocksystem.stockserver.otoco.service.OtocoOrderLifecycleListener;
import arile.toy.stocksystem.stockserver.common.tx.AfterCommit;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandRecorder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class CancelService {

    private final OrderService orderService;
    private final CancelRepository cancelRepository;
    private final OrderQueueRegistry orderQueueRegistry;
    private final CancelResponseEventPublisher cancelResponseEventPublisher;
    private final StockServerOrderResponseRepository stockServerOrderResponseRepository;
    private final AccountCommandRecorder accountCommandRecorder;   // 환불은 outbox 로
    private final OtocoOrderLifecycleListener otocoOrderLifecycleListener;
    private final QueuePositionBroadcastService queuePositionBroadcastService;

    @Transactional
    public void registerCancel(CancelRequestEvent request) {

        // 요청자가 주문 소유자가 아니거나 종목코드가 다르면 취소하지 않음 (타인 주문 취소 방지)
        // 취소 응답은 주문 소유자 채널로 발행되므로, 거부 시에는 응답을 보내지 않고 로그만 남김
        var ownedResult = orderService.updateOrderStatusByUserCancel(
                request.orderId(), request.username(), request.stockCode());

        if (ownedResult.isEmpty()) {
            log.warn("Cancel rejected: not the order owner or stock code mismatch. orderId={}, requester={}, stockCode={}",
                    request.orderId(), request.username(), request.stockCode());
            return;
        }

        UpdateOrderStatusResult result = ownedResult.get();

        var orderEntity = result.orderEntity();

        switch (result.previousStatus()) {

            case CANCELED -> cancelResponseEventPublisher.publish(
                    CancelResponseEvent.of(orderEntity, false, CancelErrorCode.ALREADY_CANCELLED));

            case FILLED -> cancelResponseEventPublisher.publish(
                    CancelResponseEvent.of(orderEntity, false, CancelErrorCode.ALREADY_FILLED));

            default -> {

                try {
                    cancelInternal(orderEntity);

                } catch (Exception e) {

                    log.error("Cancel failed. orderId={}",
                            orderEntity.getOrderId(), e);

                    cancelResponseEventPublisher.publish(
                            CancelResponseEvent.of(orderEntity, false, CancelErrorCode.INTERNAL_ERROR));
                    throw e;
                }
            }
        }
    }

    @Transactional
    public void forceCancel(Long orderId) {

        UpdateOrderStatusResult result = orderService.updateOrderStatusByCancelEvent(orderId);

        if (!result.previousStatus().isOpen()) {
            return;
        }

        var orderEntity = result.orderEntity();

        // 예외를 삼키지 않음: 환불은 outbox 기록이라 실패하면 DB 오류뿐이고, 롤백돼야 주문이 OPEN 으로 남음
        // (환불 실패를 삼키고 CANCELED 로 커밋하면 예약금이 정산 때까지 묶이고, 마감 정리의 실패 집계도 항상 0 이 된다)
        cancelInternal(orderEntity);
    }

    /**
     * 실행 순서
     * 1) 같은 트랜잭션: 취소 기록 → OTOCO 반영 → 환불 명령을 outbox 에 기록
     * 2) 커밋된 뒤: 메모리 대기열에서 제거 → 대기 순번 알림 → 취소 결과 응답
     *
     * 트랜잭션 안에서 HTTP 로 바로 환불하면 주문 행 잠금(FOR UPDATE)을 최대 10초 쥐어 그 주문을 체결하려는 시세 스레드가 멈추고,
     * 환불 뒤 커밋이 실패하면 주문은 OPEN 인데 돈은 환불된 상태가 되어 재시도 때 또 환불된다.
     * 그래서 환불은 커밋과 함께만 남기고(같이 롤백), 전송은 AccountCommandOutboxPublisher 가 requestId 로 한 번만 반영되게 보냄.
     */
    private void cancelInternal(OrderEntity orderEntity) {

        cancelRepository.save(
                CancelEntity.of(orderEntity.getOrderId())
        );

        otocoOrderLifecycleListener.onOrderCanceled(orderEntity.getOrderId());

        recordRefund(orderEntity);

        AfterCommit.run("order cancel " + orderEntity.getOrderId(), () -> {
            // 취소는 이미 커밋됨: 메모리 대기열 제거가 실패해도 성공 응답은 보냄
            // (대기열에 남더라도 체결 시 DB 상태가 CANCELED 라 OrderNotFound/잔량 0 으로 버려짐)
            try {
                orderQueueRegistry.orderCancel(
                        orderEntity.getOrderId(),
                        orderEntity.getStockCode()
                );
            } catch (Exception e) {
                log.error("Order queue remove failed after cancel commit. orderId={}", orderEntity.getOrderId(), e);
            }

            // 대기열 순번 알림은 부가 기능: 실패해도 취소 결과를 되돌리지 않음
            try {
                queuePositionBroadcastService.broadcast(orderEntity.getStockCode(), orderEntity.getOrderType());
            } catch (Exception e) {
                log.warn("Queue position broadcast failed after cancel. orderId={}", orderEntity.getOrderId(), e);
            }

            publishSuccess(orderEntity);
        });
    }

    // HTTP 환불 대신 환불 명령을 outbox 에 기록 (requestId = 주문별 고정 → 한 번만 반영)
    private void recordRefund(OrderEntity orderEntity) {

        LeverageRatio leverageRatio = orderEntity.getLeverageRatio();
        String requestId = "order:" + orderEntity.getOrderId() + ":cancel-refund";

        if (orderEntity.getOrderType() == OrderType.BUY) {

            long orderAmount = (long) orderEntity.getOrderPrice() * orderEntity.getRemainingQuantity();

            // 원금(증거금)도 fee와 동일하게 재계산(calculateMarginDeposit) 대신
            // OrderEntity에 정확히 남아있는 remainingReservedMargin을 그대로 환불.
            // 현금(SPOT) 주문은 애초에 증거금 개념이 없어 orderAmount 그대로 사용.
            long principal = leverageRatio.isSpot()
                    ? orderAmount
                    : (orderEntity.getRemainingReservedMargin() != null
                    ? orderEntity.getRemainingReservedMargin()
                    : leverageRatio.calculateMarginDeposit(orderAmount));

            long remainingFee = orderEntity.getRemainingReservedFee() != null
                    ? orderEntity.getRemainingReservedFee()
                    : 0L;

            accountCommandRecorder.recordRefundCash(requestId, orderEntity.getUsername(), principal + remainingFee,
                    orderEntity.getOrderTime());

        } else {

            accountCommandRecorder.recordRefundStock(requestId, orderEntity.getUsername(), orderEntity.getStockCode(),
                    leverageRatio, orderEntity.getRemainingQuantity(), orderEntity.getOrderTime());
        }
    }

    private void publishSuccess(OrderEntity orderEntity) {

        CancelResponseEvent event = CancelResponseEvent.of(orderEntity, true, null);

        // 환불 이후 단계이므로 Redis 응답 삭제 실패로 트랜잭션이 롤백되지 않도록 예외를 삼킴
        try {
            stockServerOrderResponseRepository.delete(event.username(), event.orderId());
        } catch (Exception e) {
            log.warn("Order response delete failed after cancel. orderId={}", event.orderId(), e);
        }

        cancelResponseEventPublisher.publish(event);
    }
}
