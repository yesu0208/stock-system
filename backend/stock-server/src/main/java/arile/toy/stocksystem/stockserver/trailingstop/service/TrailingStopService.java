package arile.toy.stocksystem.stockserver.trailingstop.service;

import arile.toy.stocksystem.stockserver.order.dto.LeverageRatio;
import arile.toy.stocksystem.stockserver.order.service.ReserveAmountCalculator;
import arile.toy.stocksystem.stockserver.trailingstop.dto.*;
import arile.toy.stocksystem.stockserver.trailingstop.entity.TrailingStopEntity;
import arile.toy.stocksystem.stockserver.trailingstop.event.StockServerTrailingStopRequestEvent;
import arile.toy.stocksystem.stockserver.trailingstop.event.publisher.TrailingStopResponseEventPublisher;
import arile.toy.stocksystem.stockserver.trailingstop.registry.TrailingStopBookRegistry;
import arile.toy.stocksystem.stockserver.trailingstop.repository.StockServerTrailingStopResponseRepository;
import arile.toy.stocksystem.stockserver.trailingstop.repository.TrailingStopRepository;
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
public class TrailingStopService {

    private final TrailingStopRepository trailingStopRepository;
    private final TrailingStopBookRegistry trailingStopBookRegistry;
    private final TrailingStopResponseEventPublisher trailingStopResponseEventPublisher;
    private final StockServerTrailingStopResponseRepository stockServerTrailingStopResponseRepository;
    private final AccountApiClient accountApiClient;
    private final ReserveAmountCalculator reserveAmountCalculator;
    private final AccountCommandRecorder accountCommandRecorder;   // 등록 실패 시 예약 무효화

    public void registerTrailingStop(StockServerTrailingStopRequestEvent request) {

        LeverageRatio leverageRatio = request.leverageRatio() == null ? LeverageRatio.SPOT : request.leverageRatio();

        int initialTriggerPrice = TrailingStopPriceCalculator.calcTrigger(
                request.trailingStopType(), request.basePrice(), request.stopPercent());

        long reserveAmount = 0L;

        // 예약 요청 ID (전송 재시도는 같은 ID → 한 번만 예약)
        String reserveRequestId = AccountApiClient.newRequestId("trailing-reserve");
        Instant reservedAt = Instant.now();   // 무효화 시 정산 전후 판단용

        if (request.trailingStopType() == TrailingStopType.BUY) {

            long orderAmount = (long) initialTriggerPrice * request.orderQuantity();
            reserveAmount = reserveAmountCalculator.calculateReserveAmount(leverageRatio, orderAmount);

            boolean reserved = accountApiClient.reserveCash(request.username(), reserveAmount, reserveRequestId);
            if (!reserved) {
                trailingStopResponseEventPublisher.publishError(request, TrailingStopResultCode.INSUFFICIENT_BALANCE);
                return;
            }

        } else {
            boolean reserved = accountApiClient.reserveStock(
                    request.username(), request.stockCode(), leverageRatio, request.orderQuantity(), reserveRequestId);

            if (!reserved) {
                trailingStopResponseEventPublisher.publishError(request, TrailingStopResultCode.INSUFFICIENT_STOCK);
                return;
            }
        }

        TrailingStopEntity savedTrailingStop = null;

        try {
            TrailingStopEntity entity = TrailingStopEntity.of(
                    request.username(),
                    request.stockCode(),
                    request.trailingStopType(),
                    leverageRatio,
                    request.orderQuantity(),
                    request.stopPercent(),
                    request.basePrice(),
                    initialTriggerPrice,
                    TrailingStopStatus.ACTIVE
            );
            savedTrailingStop = trailingStopRepository.save(entity);

            var dto = TrailingStopDto.fromEntity(savedTrailingStop);
            trailingStopBookRegistry.register(dto);

        } catch (Exception e) {
            // 저장 이후 실패 시 예약분만 환불하고 ACTIVE로 남겨 두면, 재시작 시 워밍업으로
            // 예약금 없는 트레일링 스탑이 북에 복구될 수 있음 -> 북에서 제거하고 CANCELED로 저장해 무효화
            if (savedTrailingStop != null) {
                try {
                    trailingStopBookRegistry.remove(savedTrailingStop.getStockCode(), savedTrailingStop.getTrailingStopId());
                    savedTrailingStop.changeTrailingStopStatus(TrailingStopStatus.CANCELED);
                    trailingStopRepository.save(savedTrailingStop);
                } catch (Exception cancelException) {
                    e.addSuppressed(cancelException);
                }
            }

            // 예약 무효화를 outbox 에 기록
            if (request.trailingStopType() == TrailingStopType.BUY) {
                accountCommandRecorder.recordVoidCash(reserveRequestId, request.username(), reserveAmount, reservedAt);
            } else {
                accountCommandRecorder.recordVoidStock(reserveRequestId, request.username(), request.stockCode(),
                        leverageRatio, request.orderQuantity(), reservedAt);
            }
            trailingStopResponseEventPublisher.publishError(request, TrailingStopResultCode.INTERNAL_ERROR);
            throw e;
        }

        var responseMessage = StockServerTrailingStopResponseMessage.fromDto(TrailingStopDto.fromEntity(savedTrailingStop));

        // 등록은 이미 완료됨: 응답 캐시 저장 실패가 예외로 전파되면 컨슈머 재시도로 예약·등록이 중복되므로 로그만 남김
        try {
            stockServerTrailingStopResponseRepository.save(responseMessage);
        } catch (Exception e) {
            log.warn("Trailing stop response save failed after registration. trailingStopId={}",
                    savedTrailingStop.getTrailingStopId(), e);
        }
        trailingStopResponseEventPublisher.publish(responseMessage);
    }

    @Transactional
    public UpdateTrailingStopStatusResult updateTrailingStopStatusByTrigger(Long trailingStopId) {

        TrailingStopEntity entity = trailingStopRepository.findByIdForUpdate(trailingStopId)
                .orElseThrow(() -> new IllegalArgumentException("trailing stop not found"));

        TrailingStopStatus prevStatus = entity.getTrailingStopStatus();

        if (prevStatus != TrailingStopStatus.ACTIVE) {
            return UpdateTrailingStopStatusResult.of(entity, prevStatus);
        }

        entity.changeTrailingStopStatus(TrailingStopStatus.TRIGGERED);
        return UpdateTrailingStopStatusResult.of(entity, prevStatus);
    }

    /** 시스템 강제 취소(장 마감 정리 등)용. 소유자 검증 없이 취소 상태로 변경. */
    @Transactional
    public UpdateTrailingStopStatusResult updateTrailingStopStatusByCancel(Long trailingStopId) {

        TrailingStopEntity entity = trailingStopRepository.findByIdForUpdate(trailingStopId)
                .orElseThrow(() -> new IllegalArgumentException("trailing stop not found"));

        return markCanceled(entity);
    }

    /**
     * 사용자 취소 요청용.
     * 요청자가 트레일링 스탑 소유자이고 요청 종목코드가 트레일링 스탑 종목코드와 같을 때만 취소 상태로 변경함.
     * 불일치 시 상태를 변경하지 않고 empty를 반환. (타인 트레일링 스탑 취소, 다른 샤드로의 취소 라우팅 방지)
     */
    @Transactional
    public Optional<UpdateTrailingStopStatusResult> updateTrailingStopStatusByUserCancel(
            Long trailingStopId, String username, String stockCode) {

        TrailingStopEntity entity = trailingStopRepository.findByIdForUpdate(trailingStopId)
                .orElseThrow(() -> new IllegalArgumentException("trailing stop not found"));

        if (username == null
                || !username.equals(entity.getUsername())
                || !entity.getStockCode().equals(stockCode)) {
            return Optional.empty();
        }

        return Optional.of(markCanceled(entity));
    }

    private UpdateTrailingStopStatusResult markCanceled(TrailingStopEntity entity) {

        TrailingStopStatus prevStatus = entity.getTrailingStopStatus();

        if (prevStatus == TrailingStopStatus.CANCELED || prevStatus == TrailingStopStatus.TRIGGERED) {
            return UpdateTrailingStopStatusResult.of(entity, prevStatus);
        }

        entity.changeTrailingStopStatus(TrailingStopStatus.CANCELED);
        return UpdateTrailingStopStatusResult.of(entity, prevStatus);
    }

    @Transactional
    public List<TrailingStopEntity> findAllUntriggeredTrailingStops(List<String> stockCodes) {
        return trailingStopRepository.findAllUntriggered(stockCodes);
    }

    /** warmup 용: 오늘 접수분만 */
    @Transactional(readOnly = true)
    public List<TrailingStopEntity> findAllUntriggeredTrailingStopsSince(List<String> stockCodes, java.time.Instant since) {
        return trailingStopRepository.findAllUntriggeredSince(stockCodes, since);
    }

    /** 장 전 정리 용: 전날까지 접수돼 남은 것 */
    @Transactional(readOnly = true)
    public List<TrailingStopEntity> findAllUntriggeredTrailingStopsBefore(List<String> stockCodes, java.time.Instant before) {
        return trailingStopRepository.findAllUntriggeredBefore(stockCodes, before);
    }
}
