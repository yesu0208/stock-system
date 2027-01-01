package arile.toy.stocksystem.stockserver.otoco.service;

import arile.toy.stocksystem.stockserver.common.tx.AfterCommit;
import arile.toy.stocksystem.stockserver.order.entity.OrderEntity;
import arile.toy.stocksystem.stockserver.order.event.StockServerOrderRequestEvent;
import arile.toy.stocksystem.stockserver.order.service.OrderService;
import arile.toy.stocksystem.stockserver.otoco.dto.*;
import arile.toy.stocksystem.stockserver.otoco.entity.OtocoEntity;
import arile.toy.stocksystem.stockserver.otoco.exception.OtocoExitRetryException;
import arile.toy.stocksystem.stockserver.otoco.event.publisher.OtocoResponseEventPublisher;
import arile.toy.stocksystem.stockserver.otoco.repository.OtocoRepository;
import arile.toy.stocksystem.stockserver.otoco.repository.StockServerOtocoResponseRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

@Service
@RequiredArgsConstructor
@Slf4j
public class OtocoExitTransactionalService {

    private final OtocoRepository otocoRepository;
    private final OrderService orderService;
    private final StockServerOtocoResponseRepository stockServerOtocoResponseRepository;
    private final OtocoResponseEventPublisher otocoResponseEventPublisher;

    /**
     * 청산 예약 실패 재시도
     * 진입 체결은 outbox(200ms) → 스트림 → account-server 로 비동기 반영되므로, 그 사이에 TP/SL 에 닿으면 주식 예약이 실패한다.
     * 바로 CANCELED 로 두면 사용자는 보호 주문이 사라진 줄 모르고 포지션을 들고 있게 된다.
     * 그래서 RETRY_WINDOW 동안은 WAITING_EXIT 로 두고 다음 틱에 다시 시도한다(최소 RETRY_INTERVAL 간격).
     */
    static final Duration RETRY_WINDOW = Duration.ofSeconds(30);
    static final Duration RETRY_INTERVAL = Duration.ofSeconds(1);

    private record ExitRetryState(Instant firstFailure, Instant lastAttempt) {
    }

    private final ConcurrentHashMap<Long, ExitRetryState> exitRetries = new ConcurrentHashMap<>();

    /** 테스트에서 시간을 바꿀 수 있게 (final 이 아니라 생성자 주입 대상 아님) */
    Clock clock = Clock.systemUTC();

    @Transactional
    public void triggerExit(OtocoDto dto, OtocoLeg leg) {

        OtocoEntity entity = otocoRepository.findByIdForUpdate(dto.otocoId())
                .orElseThrow(() -> new IllegalArgumentException("otoco not found"));

        if (entity.getOtocoStatus() != OtocoStatus.WAITING_EXIT) {
            exitRetries.remove(dto.otocoId());
            return;
        }

        // 직전 시도 뒤 1초가 안 지났으면 HTTP 예약을 다시 보내지 않고 다음 틱으로 미룸
        ExitRetryState retryState = exitRetries.get(dto.otocoId());
        Instant now = Instant.now(clock);
        if (retryState != null && Duration.between(retryState.lastAttempt(), now).compareTo(RETRY_INTERVAL) < 0) {
            throw new OtocoExitRetryException(dto.otocoId());
        }

        Integer exitPrice = leg == OtocoLeg.TAKE_PROFIT ? entity.getTpTriggerPrice() : entity.getSlTriggerPrice();

        StockServerOrderRequestEvent event = StockServerOrderRequestEvent.fromOtocoExit(dto, exitPrice, leg);

        // 청산용 주식은 진입 체결 시점이 아니라 여기서 일반 매도 주문처럼 예약함.
        // (진입 체결분은 account-server 반영 이후에야 보유 수량에 잡히므로 체결 직후에는 예약할 수 없음)
        // 주문 등록 중 예외: OrderService가 자체 예약분을 환불한 뒤 던지므로 그대로 전파
        // -> 롤백으로 WAITING_EXIT 유지, 트리거 서비스가 북에 다시 등록해 다음 틱에 재시도
        OrderEntity savedOrder = orderService.registerOrder(event, false);

        if (savedOrder == null) {
            // 재시도 시간 안이면 WAITING_EXIT 유지(롤백)하고 다음 틱에 다시 시도
            Instant firstFailure = retryState == null ? now : retryState.firstFailure();
            if (Duration.between(firstFailure, now).compareTo(RETRY_WINDOW) < 0) {
                exitRetries.put(dto.otocoId(), new ExitRetryState(firstFailure, now));
                log.warn("Otoco exit reservation not ready. Will retry. otocoId={}, leg={}", dto.otocoId(), leg);
                throw new OtocoExitRetryException(dto.otocoId());
            }

            // 재시도 시간이 지나도 예약 실패: 보유 수량 부족 등 (대기 중 사용자가 직접 매도한 경우 등)
            exitRetries.remove(dto.otocoId());
            failExit(entity, leg);
            return;
        }

        exitRetries.remove(dto.otocoId());
        entity.markCompleted(leg);
        otocoRepository.save(entity);

        // 응답 캐시 삭제·알림은 커밋된 뒤에만 (롤백되면 WAITING_EXIT 로 남아 다음 틱에 다시 시도함)
        // 캐시 삭제 실패는 이미 커밋된 청산 주문과 어긋나게 롤백시키지 않도록 로그만 남김
        String username = entity.getUsername();
        Long otocoId = entity.getOtocoId();
        OtocoDto completed = OtocoDto.fromEntity(entity);
        AfterCommit.run("otoco exit triggered " + otocoId, () -> {
            try {
                stockServerOtocoResponseRepository.delete(username, otocoId);
            } catch (Exception e) {
                log.warn("Otoco response delete failed after exit trigger. otocoId={}", otocoId, e);
            }
            otocoResponseEventPublisher.publishExitTriggered(completed, leg);
        });
    }

    private void failExit(OtocoEntity entity, OtocoLeg leg) {

        log.warn("Otoco exit order rejected (stock reservation failed). otocoId={}, username={}, leg={}",
                entity.getOtocoId(), entity.getUsername(), leg);

        entity.changeStatus(OtocoStatus.CANCELED);
        otocoRepository.save(entity);

        // 응답 캐시 삭제·실패 알림은 CANCELED 가 커밋된 뒤에만
        String username = entity.getUsername();
        Long otocoId = entity.getOtocoId();
        OtocoDto failed = OtocoDto.fromEntity(entity);
        AfterCommit.run("otoco exit failed " + otocoId, () -> {
            try {
                stockServerOtocoResponseRepository.delete(username, otocoId);
            } catch (Exception e) {
                log.warn("Otoco response delete failed after exit failure. otocoId={}", otocoId, e);
            }
            otocoResponseEventPublisher.publishExitFailed(failed, OtocoResultCode.INTERNAL_ERROR);
        });
    }
}
