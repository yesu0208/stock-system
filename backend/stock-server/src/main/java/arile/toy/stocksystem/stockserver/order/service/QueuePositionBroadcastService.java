package arile.toy.stocksystem.stockserver.order.service;

import arile.toy.stocksystem.stockserver.order.dto.OrderDto;
import arile.toy.stocksystem.stockserver.order.dto.OrderQueueRegistry;
import arile.toy.stocksystem.stockserver.order.dto.OrderType;
import arile.toy.stocksystem.stockserver.order.event.QueuePositionEvent;
import arile.toy.stocksystem.stockserver.order.event.publisher.QueuePositionEventPublisher;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 특정 종목/방향(매수/매도)의 미체결 주문 큐가 변경된 직후 호출
 * 각 주문마다 "자신보다 앞선 주문들의 미체결 잔량 합계"를 해당 주문의 소유자에게 개별로 발행
 *
 * 대기 순번 알림 묶기 (주문 등록·체결·취소마다 바로 전원에게 발행하지 않음)
 *  - broadcast: 바로 계산하지 않고 '바뀜' 표시만 → 종목·방향별로 최대 1초에 1번(flush) 계산
 *  - flush: 주문장이 이미 가격·시간 순으로 정렬돼 있어 한 번 훑기만 하고, 앞선 수량이 지난번과 달라진 주문에게만 발행
 *  - 새 주문 본인의 순번은 등록 직후 바로 보냄 (앞선 가격 잔량 합 + 같은 가격 앞선 잔량, 전체 정렬 없음)
 *  - 30초마다 한 번은 바뀌지 않은 주문에게도 다시 보냄 → 새로 접속한 화면(재연결·다른 기기)도 30초 안에 순번을 받음
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class QueuePositionBroadcastService {

    private final OrderQueueRegistry orderQueueRegistry;
    private final QueuePositionEventPublisher queuePositionEventPublisher;

    private MeterRegistry meterRegistry = Metrics.globalRegistry;

    /** 종목·방향 */
    record SideKey(String stockCode, OrderType orderType) {
    }

    /** 순번이 바뀌었을 수 있는 종목·방향 */
    private final Set<SideKey> dirty = ConcurrentHashMap.newKeySet();

    /** 마지막으로 보낸 앞선 수량 (종목·방향 → 주문번호 → 수량) */
    private final Map<SideKey, Map<Long, Long>> lastSent = new ConcurrentHashMap<>();

    /** 바뀌지 않은 주문에게도 다시 보내는 주기 */
    static final Duration FULL_REFRESH_INTERVAL = Duration.ofSeconds(30);
    private final Map<SideKey, Instant> lastFullPublish = new ConcurrentHashMap<>();
    Clock clock = Clock.systemUTC();

    @Autowired
    public void setMeterRegistry(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /** 체결·취소 뒤: 표시만 하고 flush 에서 바뀐 주문에게만 발행 */
    public void broadcast(String stockCode, OrderType orderType) {
        dirty.add(new SideKey(stockCode, orderType));
    }

    /**
     * 새 주문 등록 뒤: 본인 순번은 바로 발행, 그 뒤 주문들은 flush 에서
     * 주문장에 없으면(즉시 체결 등) 본인 발행은 생략
     */
    public void broadcastFrom(String stockCode, OrderType orderType, Long orderId) {
        SideKey key = new SideKey(stockCode, orderType);
        dirty.add(key);

        OrderDto order = orderQueueRegistry.find(stockCode, orderId).orElse(null);
        long ahead = orderQueueRegistry.quantityAhead(stockCode, orderId);
        if (order == null || ahead < 0) {
            return;
        }
        publish(key, order, ahead);
    }

    /** 표시된 종목·방향만 계산해 바뀐 주문에게 발행 (최대 1초에 1번) */
    @Scheduled(fixedDelayString = "${queue-position.flush-interval-ms:1000}")
    public void flush() {
        for (SideKey key : List.copyOf(dirty)) {
            // 스냅샷을 뜨기 전에 표시를 지움 → 그 뒤의 변경은 다시 표시되어 다음 flush 에서 처리
            dirty.remove(key);
            publishChanged(key);
        }
    }

    /**
     * 30초마다 기록이 있는 종목·방향을 모두 다시 표시
     *  - 다음 flush 가 전체 재발행 주기(30초)가 지난 쪽은 모든 주문에게 다시 보냄 (새로 접속한 화면용)
     *  - 체결·취소 없이 주문장에서 빠진 주문(장 마감 정리 등)의 기록도 지움
     */
    @Scheduled(fixedDelay = 30_000L, initialDelay = 30_000L)
    public void sweep() {
        dirty.addAll(lastSent.keySet());
    }

    private void publishChanged(SideKey key) {
        Timer.Sample sample = Timer.start(meterRegistry);
        List<OrderDto> ranked = orderQueueRegistry.snapshotRanked(key.stockCode(), key.orderType());
        Map<Long, Long> sent = lastSent.computeIfAbsent(key, k -> new ConcurrentHashMap<>());

        // 처음 보는 종목·방향은 기록이 없어 어차피 전원에게 보내므로 주기만 시작
        Instant now = clock.instant();
        Instant lastFull = lastFullPublish.putIfAbsent(key, now);
        boolean fullRefresh = lastFull != null && !now.isBefore(lastFull.plus(FULL_REFRESH_INTERVAL));
        if (fullRefresh) {
            lastFullPublish.put(key, now);
        }

        Set<Long> present = new HashSet<>();
        int published = 0;
        long quantityAhead = 0;
        for (OrderDto order : ranked) {
            present.add(order.orderId());
            Long previous = sent.get(order.orderId());
            if (fullRefresh || previous == null || previous != quantityAhead) {
                if (publish(key, order, quantityAhead)) {
                    published++;
                }
            }
            quantityAhead += order.remainingQuantity();
        }
        sent.keySet().retainAll(present);
        if (ranked.isEmpty()) {
            lastSent.remove(key);
            lastFullPublish.remove(key);
        }

        meterRegistry.summary("queue.position.broadcast.size", "side", key.orderType().name())
                .record(published);

        sample.stop(Timer.builder("queue.position.broadcast")
                .tag("side", key.orderType().name())
                .publishPercentileHistogram()
                .register(meterRegistry));
    }

    /** 발행 성공 시 기록, 실패하면 다음 flush 에서 다시 시도하도록 표시 */
    private boolean publish(SideKey key, OrderDto order, long quantityAhead) {
        try {
            queuePositionEventPublisher.publish(
                    QueuePositionEvent.of(order.orderId(), order.username(), key.stockCode(), quantityAhead)
            );
            lastSent.computeIfAbsent(key, k -> new ConcurrentHashMap<>()).put(order.orderId(), quantityAhead);
            return true;
        } catch (Exception e) {
            log.warn("QueuePositionEvent 발행 실패. orderId={}, username={}",
                    order.orderId(), order.username(), e);
            dirty.add(key);
            return false;
        }
    }
}
