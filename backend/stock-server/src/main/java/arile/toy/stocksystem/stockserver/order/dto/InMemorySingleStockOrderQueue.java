package arile.toy.stocksystem.stockserver.order.dto;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 한 종목의 주문장 — '가격별 줄' 구조
 *
 * 가격(TreeMap) → 가격 레벨(같은 가격 안은 주문 시각·주문번호 순 TreeSet) + 주문번호 색인 + 레벨별 잔량 합
 *  - 최우선 주문 확인: peek (꺼냈다 넣기 없음)
 *  - 취소: 색인으로 바로 찾아 O(log n)
 *  - 순번 스냅샷: 이미 정렬된 순서로 한 번 훑기 (정렬 없음)
 *  - 대기 순번: 앞선 가격 레벨의 잔량 합 + 같은 가격에서 앞선 주문의 잔량
 *
 * 매칭(체결 스레드)·등록·취소·순번 계산이 서로 다른 스레드에서 올 수 있어 모든 메서드를 동기화
 * (종목별 객체라 경합이 거의 없고, 종목별 단일 실행기로 처리하더라도 안전망으로 유지)
 */
public class InMemorySingleStockOrderQueue implements SingleStockOrderQueue {

    /** 같은 가격 안에서는 먼저 들어온 주문 우선 (같은 시각이면 주문번호 순) */
    private static final Comparator<OrderDto> TIME_PRIORITY =
            Comparator.comparing(OrderDto::orderTime, Comparator.nullsFirst(Comparator.naturalOrder()))
                    .thenComparing(OrderDto::orderId, Comparator.nullsFirst(Comparator.naturalOrder()));

    /** 같은 가격의 주문 줄 + 잔량 합 */
    private static final class PriceLevel {
        private final TreeSet<OrderDto> orders = new TreeSet<>(TIME_PRIORITY);
        private long remainingSum;
    }

    /** 매수: 비싼 가격부터 */
    private final TreeMap<Integer, PriceLevel> buyLevels = new TreeMap<>(Comparator.reverseOrder());
    /** 매도: 싼 가격부터 */
    private final TreeMap<Integer, PriceLevel> sellLevels = new TreeMap<>();
    /** 주문번호 → 주문장에 들어 있는 주문 */
    private final Map<Long, OrderDto> index = new HashMap<>();

    @Override
    public synchronized void orderEnqueue(OrderDto orderDto) {
        // 같은 주문이 다시 들어오면(재기동 복원과 등록이 겹치는 경우 등) 중복으로 쌓지 않고 교체
        OrderDto previous = index.remove(orderDto.orderId());
        if (previous != null) {
            removeFromLevel(previous);
        }
        PriceLevel level = levels(orderDto.orderType())
                .computeIfAbsent(orderDto.orderPrice(), price -> new PriceLevel());
        level.orders.add(orderDto);
        level.remainingSum += remaining(orderDto);
        index.put(orderDto.orderId(), orderDto);
    }

    @Override
    public synchronized Optional<OrderDto> peekBuy() {
        return Optional.ofNullable(first(buyLevels));
    }

    @Override
    public synchronized Optional<OrderDto> peekSell() {
        return Optional.ofNullable(first(sellLevels));
    }

    @Override
    public synchronized OrderDto pollBuy() {
        return pollFirst(buyLevels);
    }

    @Override
    public synchronized OrderDto pollSell() {
        return pollFirst(sellLevels);
    }

    @Override
    public synchronized boolean removeByOrderId(Long orderId) {
        OrderDto order = index.remove(orderId);
        if (order == null) {
            return false;
        }
        removeFromLevel(order);
        return true;
    }

    /**
     * 부분 체결 후 잔량 갱신 — 자리(가격·시각 순서)는 그대로
     * 그 사이 취소되어 주문장에 없으면 되살리지 않음 (꺼냈다 다시 넣으면 취소된 주문이 되살아날 수 있음)
     */
    @Override
    public synchronized boolean replaceIfPresent(OrderDto updated) {
        OrderDto current = index.get(updated.orderId());
        if (current == null) {
            return false;
        }
        removeFromLevel(current);
        index.remove(current.orderId());
        orderEnqueue(updated);
        return true;
    }

    @Override
    public synchronized List<OrderDto> snapshotRanked(OrderType orderType) {
        List<OrderDto> ranked = new ArrayList<>(index.size());
        for (PriceLevel level : levels(orderType).values()) {
            ranked.addAll(level.orders);
        }
        return ranked;
    }

    /**
     * 이 주문보다 앞선 잔량 합 (앞선 가격 레벨 전체 + 같은 가격에서 먼저 들어온 주문)
     * 주문장에 없으면 -1
     */
    @Override
    public synchronized long quantityAhead(Long orderId) {
        OrderDto order = index.get(orderId);
        if (order == null) {
            return -1;
        }
        TreeMap<Integer, PriceLevel> levels = levels(order.orderType());
        long ahead = 0;
        for (PriceLevel better : levels.headMap(order.orderPrice(), false).values()) {
            ahead += better.remainingSum;
        }
        PriceLevel level = levels.get(order.orderPrice());
        for (OrderDto earlier : level.orders.headSet(order, false)) {
            ahead += remaining(earlier);
        }
        return ahead;
    }

    /** 해당 방향 주문 수 */
    @Override
    public synchronized int size(OrderType orderType) {
        int size = 0;
        for (PriceLevel level : levels(orderType).values()) {
            size += level.orders.size();
        }
        return size;
    }

    /** 주문장에 있는 주문 */
    @Override
    public synchronized Optional<OrderDto> find(Long orderId) {
        return Optional.ofNullable(index.get(orderId));
    }

    // ---------------------------------------------------------------- 내부

    private TreeMap<Integer, PriceLevel> levels(OrderType orderType) {
        return orderType == OrderType.BUY ? buyLevels : sellLevels;
    }

    private static OrderDto first(TreeMap<Integer, PriceLevel> levels) {
        var best = levels.firstEntry();
        return best == null ? null : best.getValue().orders.first();
    }

    private OrderDto pollFirst(TreeMap<Integer, PriceLevel> levels) {
        var best = levels.firstEntry();
        if (best == null) {
            return null;
        }
        PriceLevel level = best.getValue();
        OrderDto order = level.orders.pollFirst();
        level.remainingSum -= remaining(order);
        if (level.orders.isEmpty()) {
            levels.remove(best.getKey());
        }
        index.remove(order.orderId());
        return order;
    }

    /** 가격 레벨에서만 뺌 (색인은 호출부가 관리) */
    private void removeFromLevel(OrderDto order) {
        TreeMap<Integer, PriceLevel> levels = levels(order.orderType());
        PriceLevel level = levels.get(order.orderPrice());
        if (level == null || !level.orders.remove(order)) {
            return;
        }
        level.remainingSum -= remaining(order);
        if (level.orders.isEmpty()) {
            levels.remove(order.orderPrice());
        }
    }

    private static long remaining(OrderDto order) {
        return order.remainingQuantity() == null ? 0 : order.remainingQuantity();
    }
}
