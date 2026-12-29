package arile.toy.stocksystem.stockserver.common.cache;

import arile.toy.stocksystem.stockserver.alert.dto.StockServerAlertResponseMessage;
import arile.toy.stocksystem.stockserver.alert.repository.StockServerAlertResponseRepository;
import arile.toy.stocksystem.stockserver.alert.service.AlertService;
import arile.toy.stocksystem.stockserver.autoorder.dto.StockServerAutoOrderResponseMessage;
import arile.toy.stocksystem.stockserver.autoorder.repository.StockServerAutoOrderResponseRepository;
import arile.toy.stocksystem.stockserver.autoorder.service.AutoOrderService;
import arile.toy.stocksystem.stockserver.common.time.MarketDay;
import arile.toy.stocksystem.stockserver.external.stock.manager.ExternalStockProperties;
import arile.toy.stocksystem.stockserver.order.dto.StockServerOrderResponseMessage;
import arile.toy.stocksystem.stockserver.order.repository.StockServerOrderResponseRepository;
import arile.toy.stocksystem.stockserver.order.service.OrderService;
import arile.toy.stocksystem.stockserver.otoco.dto.StockServerOtocoResponseMessage;
import arile.toy.stocksystem.stockserver.otoco.repository.StockServerOtocoResponseRepository;
import arile.toy.stocksystem.stockserver.otoco.service.OtocoService;
import arile.toy.stocksystem.stockserver.trailingstop.dto.StockServerTrailingStopResponseMessage;
import arile.toy.stocksystem.stockserver.trailingstop.dto.TrailingStopDto;
import arile.toy.stocksystem.stockserver.trailingstop.repository.StockServerTrailingStopResponseRepository;
import arile.toy.stocksystem.stockserver.trailingstop.service.TrailingStopService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.function.IntSupplier;

/**
 * 사용자 화면용 응답 캐시(미체결 주문·자동주문·트레일링 스탑·OTOCO·알림)를 DB 기준으로 다시 맞춤.
 *
 * 응답 캐시 쓰기·삭제 실패는 등록·취소 자체를 되돌리지 않도록 로그만 남기므로(중복 처리 방지), 화면 목록이 DB 와 어긋날 수 있다.
 * - 서버 시작 직후(warmup 뒤): 빠진 항목은 다시 쓰고, 이미 끝난 항목은 지움
 * - 장 전 정리(08:40) 뒤: 같은 방식으로 한 번 더 (서버가 며칠씩 재시작 없이 돌 때 대비)
 * 그룹(A·B)이 같은 사용자 키를 함께 쓰므로 내 담당 종목의 항목만 다룬다.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ResponseCacheRebuilder {

    private final ExternalStockProperties externalStockProperties;

    private final OrderService orderService;
    private final AutoOrderService autoOrderService;
    private final TrailingStopService trailingStopService;
    private final OtocoService otocoService;
    private final AlertService alertService;

    private final StockServerOrderResponseRepository orderResponseRepository;
    private final StockServerAutoOrderResponseRepository autoOrderResponseRepository;
    private final StockServerTrailingStopResponseRepository trailingStopResponseRepository;
    private final StockServerOtocoResponseRepository otocoResponseRepository;
    private final StockServerAlertResponseRepository alertResponseRepository;

    @Order(10)   // 각 대기열 warmup(@Order(0)) 뒤
    @EventListener(ApplicationReadyEvent.class)
    public void rebuildOnStartup() {
        rebuild(externalStockProperties.getOpen());
    }

    public void rebuild(List<String> stockCodes) {
        if (stockCodes == null || stockCodes.isEmpty()) {
            return;
        }
        Instant since = MarketDay.startOfToday();

        run("order", () -> orderResponseRepository.rebuild(stockCodes,
                orderService.findAllUnfilledOrdersSince(stockCodes, since).stream()
                        .map(StockServerOrderResponseMessage::fromEntity).toList()));

        run("auto-order", () -> autoOrderResponseRepository.rebuild(stockCodes,
                autoOrderService.findAllUntriggeredAutoOrdersSince(stockCodes, since).stream()
                        .map(StockServerAutoOrderResponseMessage::fromEntity).toList()));

        run("trailing-stop", () -> trailingStopResponseRepository.rebuild(stockCodes,
                trailingStopService.findAllUntriggeredTrailingStopsSince(stockCodes, since).stream()
                        .map(entity -> StockServerTrailingStopResponseMessage.fromDto(TrailingStopDto.fromEntity(entity)))
                        .toList()));

        run("otoco", () -> otocoResponseRepository.rebuild(stockCodes,
                otocoService.findAllUnfinishedOtocosSince(stockCodes, since).stream()
                        .map(StockServerOtocoResponseMessage::fromEntity).toList()));

        // 알림은 날짜를 넘겨 유지됨 → 날짜 조건 없이 열린 것 전부
        run("alert", () -> alertResponseRepository.rebuild(stockCodes,
                alertService.findAllActiveAlerts(stockCodes).stream()
                        .map(StockServerAlertResponseMessage::fromEntity).toList()));
    }

    /** 한 종류가 실패해도 나머지는 계속 */
    private void run(String kind, IntSupplier rebuild) {
        try {
            int removed = rebuild.getAsInt();
            log.info("[ResponseCache] rebuilt. kind={}, removedStale={}", kind, removed);
        } catch (Exception e) {
            log.warn("[ResponseCache] rebuild failed. kind={}", kind, e);
        }
    }
}
