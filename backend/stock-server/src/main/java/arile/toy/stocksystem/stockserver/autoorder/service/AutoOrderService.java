package arile.toy.stocksystem.stockserver.autoorder.service;

import arile.toy.stocksystem.stockserver.autoorder.dto.*;
import arile.toy.stocksystem.stockserver.autoorder.entity.AutoOrderEntity;
import arile.toy.stocksystem.stockserver.autoorder.event.StockServerAutoOrderRequestEvent;
import arile.toy.stocksystem.stockserver.autoorder.event.publisher.AutoOrderResponseEventPublisher;
import arile.toy.stocksystem.stockserver.autoorder.repository.AutoOrderRepository;
import arile.toy.stocksystem.stockserver.autoorder.repository.StockServerAutoOrderResponseRepository;
import arile.toy.stocksystem.stockserver.order.dto.LeverageRatio;
import arile.toy.stocksystem.stockserver.order.service.ReserveAmountCalculator;
import arile.toy.stocksystem.stockserver.useraccount.client.AccountApiClient;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandRecorder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.time.Instant;

@Service
@RequiredArgsConstructor
@Slf4j
public class AutoOrderService {

    private final AutoOrderRepository autoOrderRepository;
    private final AutoOrderQueueRegistry autoOrderQueueRegistry;
    private final AutoOrderResponseEventPublisher autoOrderResponseEventPublisher;
    private final StockServerAutoOrderResponseRepository stockServerAutoOrderResponseRepository;
    private final AccountApiClient accountApiClient;
    private final ReserveAmountCalculator reserveAmountCalculator;
    private final AccountCommandRecorder accountCommandRecorder;   // 등록 실패 시 예약 무효화

    public void registerAutoOrder(StockServerAutoOrderRequestEvent request) {

        long orderAmount = (long) request.orderPrice() * request.orderQuantity();
        LeverageRatio leverageRatio = request.leverageRatio() == null ? LeverageRatio.SPOT : request.leverageRatio();
        long reserveAmount = reserveAmountCalculator.calculateReserveAmount(leverageRatio, orderAmount);

        // 예약 요청 ID (전송 재시도는 같은 ID → 한 번만 예약)
        String reserveRequestId = AccountApiClient.newRequestId("auto-reserve");
        Instant reservedAt = Instant.now();   // 무효화 시 정산 전후 판단용

        if (request.autoOrderType() == AutoOrderType.BUY) {
            boolean reserved = accountApiClient
                    .reserveCash(request.username(), reserveAmount, reserveRequestId);

            if (!reserved) {
                autoOrderResponseEventPublisher.publishError(request, AutoOrderResultCode.INSUFFICIENT_BALANCE);
                return;
            }
        } else {
            boolean reserved = accountApiClient.reserveStock(
                    request.username(), request.stockCode(), leverageRatio, request.orderQuantity(), reserveRequestId);

            if (!reserved) {
                autoOrderResponseEventPublisher.publishError(request, AutoOrderResultCode.INSUFFICIENT_STOCK);
                return;
            }
        }

        AutoOrderEntity savedAutoOrder = null;

        try {
            AutoOrderEntity autoOrderEntity = AutoOrderEntity.of(
                    request.username(),
                    request.stockCode(),
                    request.autoOrderType(),
                    leverageRatio,
                    request.triggerPrice(),
                    request.orderPrice(),
                    request.orderQuantity(),
                    AutoOrderStatus.ACTIVE
            );
            savedAutoOrder = autoOrderRepository.save(autoOrderEntity);

            var autoOrderDto = AutoOrderDto.fromEntity(savedAutoOrder);
            autoOrderQueueRegistry.autoOrderEnqueue(autoOrderDto);

        } catch (Exception e) {
            // 저장 이후 실패 시 예약분만 환불하고 ACTIVE로 남겨 두면, 재시작 시 워밍업으로
            // 예약금 없는 자동주문이 대기열에 복구될 수 있음 -> 대기열에서 제거하고 CANCELED로 저장해 무효화
            if (savedAutoOrder != null) {
                try {
                    autoOrderQueueRegistry.autoOrderCancel(savedAutoOrder.getAutoOrderId(), savedAutoOrder.getStockCode());
                    savedAutoOrder.changeAutoOrderStatus(AutoOrderStatus.CANCELED);
                    autoOrderRepository.save(savedAutoOrder);
                } catch (Exception cancelException) {
                    e.addSuppressed(cancelException);
                }
            }

            // 예약 무효화를 outbox 에 기록 (별도 트랜잭션으로 바로 커밋, 전송은 outbox 전송기가 재시도)
            if (request.autoOrderType() == AutoOrderType.BUY) {
                accountCommandRecorder.recordVoidCash(reserveRequestId, request.username(), reserveAmount, reservedAt);
            } else {
                accountCommandRecorder.recordVoidStock(reserveRequestId, request.username(), request.stockCode(),
                        leverageRatio, request.orderQuantity(), reservedAt);
            }
            autoOrderResponseEventPublisher.publishError(request, AutoOrderResultCode.INTERNAL_ERROR);
            throw e;
        }

        var autoOrderResponseMessage = new StockServerAutoOrderResponseMessage(savedAutoOrder.getAutoOrderId(),
                savedAutoOrder.getUsername(), savedAutoOrder.getStockCode(),
                savedAutoOrder.getAutoOrderType(), savedAutoOrder.getLeverageRatio(), savedAutoOrder.getTriggerPrice(),
                savedAutoOrder.getOrderPrice(), savedAutoOrder.getOrderQuantity(),
                savedAutoOrder.getOrderTime());

        // 등록은 이미 완료됨: 응답 캐시 저장 실패가 예외로 전파되면 컨슈머 재시도로 예약·등록이 중복되므로 로그만 남김
        try {
            stockServerAutoOrderResponseRepository.save(autoOrderResponseMessage);
        } catch (Exception e) {
            log.warn("Auto order response save failed after registration. autoOrderId={}",
                    savedAutoOrder.getAutoOrderId(), e);
        }
        autoOrderResponseEventPublisher.publish(autoOrderResponseMessage);
    }

    /** 시스템 강제 취소(장 마감 정리 등)용. 소유자 검증 없이 취소 상태로 변경한다. */
    @Transactional
    public UpdateAutoOrderStatusResult updateAutoOrderStatusByCancel(Long autoOrderId) {

        AutoOrderEntity autoOrderEntity = autoOrderRepository.findByIdForUpdate(autoOrderId)
                .orElseThrow(() -> new IllegalArgumentException("auto order not found"));

        return markCanceled(autoOrderEntity);
    }

    /**
     * 사용자 취소 요청용.
     * 요청자가 자동 주문 소유자이고 요청 종목코드가 자동 주문 종목코드와 같을 때만 취소 상태로 변경.
     * 불일치 시 상태를 변경하지 않고 empty를 반환. (타인 자동 주문 취소, 다른 샤드로의 취소 라우팅 방지)
     */
    @Transactional
    public Optional<UpdateAutoOrderStatusResult> updateAutoOrderStatusByUserCancel(
            Long autoOrderId, String username, String stockCode) {

        AutoOrderEntity autoOrderEntity = autoOrderRepository.findByIdForUpdate(autoOrderId)
                .orElseThrow(() -> new IllegalArgumentException("auto order not found"));

        if (username == null
                || !username.equals(autoOrderEntity.getUsername())
                || !autoOrderEntity.getStockCode().equals(stockCode)) {
            return Optional.empty();
        }

        return Optional.of(markCanceled(autoOrderEntity));
    }

    private UpdateAutoOrderStatusResult markCanceled(AutoOrderEntity autoOrderEntity) {

        AutoOrderStatus prevStatus = autoOrderEntity.getAutoOrderStatus();

        if (prevStatus == AutoOrderStatus.CANCELED ||
                prevStatus == AutoOrderStatus.TRIGGERED) {
            return UpdateAutoOrderStatusResult.of(autoOrderEntity, prevStatus);
        }

        autoOrderEntity.changeAutoOrderStatus(AutoOrderStatus.CANCELED);
        return UpdateAutoOrderStatusResult.of(autoOrderEntity, prevStatus);
    }

    @Transactional
    public UpdateAutoOrderStatusResult updateAutoOrderStatusByTrigger(Long autoOrderId) {

        AutoOrderEntity autoOrderEntity = autoOrderRepository.findByIdForUpdate(autoOrderId)
                .orElseThrow(() -> new IllegalArgumentException("auto order not found"));

        AutoOrderStatus prevStatus = autoOrderEntity.getAutoOrderStatus();

        if (prevStatus != AutoOrderStatus.ACTIVE) {
            return UpdateAutoOrderStatusResult.of(autoOrderEntity, prevStatus);
        }

        autoOrderEntity.changeAutoOrderStatus(AutoOrderStatus.TRIGGERED);
        return UpdateAutoOrderStatusResult.of(autoOrderEntity, prevStatus);
    }

    @Transactional
    public List<AutoOrderEntity> findAllUntriggeredAutoOrders(List<String> stockCodes) {
        return autoOrderRepository.findAllUntriggered(stockCodes);
    }

    /** warmup 용: 오늘 접수분만 */
    @Transactional(readOnly = true)
    public List<AutoOrderEntity> findAllUntriggeredAutoOrdersSince(List<String> stockCodes, java.time.Instant since) {
        return autoOrderRepository.findAllUntriggeredSince(stockCodes, since);
    }

    /** 장 전 정리 용: 전날까지 접수돼 남은 것 */
    @Transactional(readOnly = true)
    public List<AutoOrderEntity> findAllUntriggeredAutoOrdersBefore(List<String> stockCodes, java.time.Instant before) {
        return autoOrderRepository.findAllUntriggeredBefore(stockCodes, before);
    }
}
