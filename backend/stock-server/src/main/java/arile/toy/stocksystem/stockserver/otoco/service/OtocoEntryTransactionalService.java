package arile.toy.stocksystem.stockserver.otoco.service;

import arile.toy.stocksystem.stockserver.common.tx.AfterCommit;
import arile.toy.stocksystem.stockserver.order.entity.OrderEntity;
import arile.toy.stocksystem.stockserver.order.event.StockServerOrderRequestEvent;
import arile.toy.stocksystem.stockserver.order.service.OrderService;
import arile.toy.stocksystem.stockserver.order.service.ReserveAmountCalculator;
import arile.toy.stocksystem.stockserver.otoco.dto.*;
import arile.toy.stocksystem.stockserver.otoco.entity.OtocoEntity;
import arile.toy.stocksystem.stockserver.otoco.event.publisher.OtocoResponseEventPublisher;
import arile.toy.stocksystem.stockserver.otoco.repository.OtocoRepository;
import arile.toy.stocksystem.stockserver.otoco.repository.StockServerOtocoResponseRepository;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandRecorder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class OtocoEntryTransactionalService {

    private final OtocoRepository otocoRepository;
    private final OrderService orderService;
    private final StockServerOtocoResponseRepository stockServerOtocoResponseRepository;
    private final OtocoResponseEventPublisher otocoResponseEventPublisher;
    private final AccountCommandRecorder accountCommandRecorder;   // 보상 환불은 outbox 로
    private final ReserveAmountCalculator reserveAmountCalculator;

    @Transactional
    public void triggerEntryAndRegisterOrder(OtocoDto dto) {

        OtocoEntity entity = otocoRepository.findByIdForUpdate(dto.otocoId())
                .orElseThrow(() -> new IllegalArgumentException("otoco not found"));

        if (entity.getOtocoStatus() != OtocoStatus.WAITING_ENTRY) {
            return;
        }

        StockServerOrderRequestEvent event = StockServerOrderRequestEvent.fromOtocoEntry(dto);

        // 주문 등록 중 예외: 주문 저장이 이 트랜잭션에 참여하므로 롤백되어야 함.
        // 여기서 환불하면 롤백으로 WAITING_ENTRY가 되살아난 뒤 재발동 시 예약 없이 주문될 수 있으므로
        // 환불하지 않고 예외를 전파 -> 트리거 서비스가 북에 다시 등록해 다음 틱에 재시도 (예약은 그대로 유지)
        OrderEntity savedOrder = orderService.registerOrder(event, true);

        if (savedOrder == null) {
            compensateFailedEntry(entity);
            return;
        }

        entity.setEntryOrderId(savedOrder.getOrderId());
        entity.changeStatus(OtocoStatus.ENTRY_ORDER_PLACED);
        otocoRepository.save(entity);

        // 응답 캐시·알림은 커밋된 뒤에만 (롤백되면 WAITING_ENTRY 로 남으므로 '진입 발동'을 알리면 안 됨)
        // 캐시 갱신 실패는 이미 커밋된 주문과 어긋나게 롤백시키지 않도록 로그만 남김
        String username = entity.getUsername();
        Long otocoId = entity.getOtocoId();
        StockServerOtocoResponseMessage response = StockServerOtocoResponseMessage.fromEntity(entity);
        OtocoDto triggered = OtocoDto.fromEntity(entity);
        AfterCommit.run("otoco entry triggered " + otocoId, () -> {
            try {
                stockServerOtocoResponseRepository.update(username, otocoId, response);
            } catch (Exception e) {
                log.warn("Otoco response update failed after entry trigger. otocoId={}", otocoId, e);
            }
            otocoResponseEventPublisher.publishEntryTriggered(triggered);
        });
    }

    private void compensateFailedEntry(OtocoEntity entity) {

        entity.changeStatus(OtocoStatus.CANCELED);
        otocoRepository.saveAndFlush(entity);

        long orderAmount = (long) entity.getEntryTriggerPrice() * entity.getOrderQuantity();
        long refundAmount = reserveAmountCalculator.calculateReserveAmount(entity.getLeverageRatio(), orderAmount);

        // CANCELED 변경과 같은 트랜잭션에서 환불 명령을 기록 (같이 커밋·같이 롤백)
        // HTTP 로 바로 환불하면 실패 시 'CRITICAL' 로그만 남고 예약금이 묶인다 → outbox 로 기록
        accountCommandRecorder.recordRefundCash("otoco:" + entity.getOtocoId() + ":entry-refund",
                entity.getUsername(), refundAmount, entity.getOrderTime());

        // 응답 캐시 삭제·실패 알림은 CANCELED·환불 기록이 커밋된 뒤에만
        String username = entity.getUsername();
        Long otocoId = entity.getOtocoId();
        OtocoDto failed = OtocoDto.fromEntity(entity);
        AfterCommit.run("otoco entry failed " + otocoId, () -> {
            try {
                stockServerOtocoResponseRepository.delete(username, otocoId);
            } catch (Exception e) {
                log.warn("Otoco response delete failed after entry compensation. otocoId={}", otocoId, e);
            }
            otocoResponseEventPublisher.publishEntryFailed(failed, OtocoResultCode.ENTRY_FAILED);
        });
    }
}
