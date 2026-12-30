package arile.toy.stocksystem.stockserver.trade.quote;

import arile.toy.stocksystem.stockserver.external.stock.event.PriceLevel;
import arile.toy.stocksystem.stockserver.external.stock.message.BidAskPriceTickMessage;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 종목별 최신 호가(H0STASP0) 스냅샷 + 우리 주문이 그 호가에서 이미 가져간 수량
 *
 * 등록 즉시 체결(시장성 지정가·시장가)은 실제 시장의 상대 호가 잔량 안에서만 체결함.
 * 같은 스냅샷을 여러 주문이 겹쳐 쓰지 않도록, 새 스냅샷이 오기 전까지 가격별로 가져간 수량을 빼서 계산
 * (새 스냅샷이 오면 실제 잔량이 반영되므로 가져간 기록을 비움)
 */
@Component
public class QuoteBook {

    /** 매도 호가(asks, 싼 것부터)·매수 호가(bids, 비싼 것부터)와 가져간 수량 */
    static final class Snapshot {
        final List<PriceLevel> asks;
        final List<PriceLevel> bids;
        final Map<Integer, Long> takenAsk = new ConcurrentHashMap<>();
        final Map<Integer, Long> takenBid = new ConcurrentHashMap<>();

        Snapshot(List<PriceLevel> asks, List<PriceLevel> bids) {
            this.asks = asks == null ? List.of() : List.copyOf(asks);
            this.bids = bids == null ? List.of() : List.copyOf(bids);
        }
    }

    /** 체결에 쓸 수 있는 호가 한 칸 */
    public record Level(int price, long available) {
    }

    private final Map<String, Snapshot> snapshots = new ConcurrentHashMap<>();

    /** 호가 메시지를 받을 때마다 (BidAskPriceTickMessageHandler) */
    public void update(BidAskPriceTickMessage message) {
        snapshots.put(message.stockCode(), new Snapshot(message.asks(), message.bids()));
    }

    /**
     * 매수 주문이 지금 가져갈 수 있는 매도 호가 (싼 것부터, 지정가 이하만)
     */
    public List<Level> askLevelsUpTo(String stockCode, int limitPrice) {
        Snapshot snapshot = snapshots.get(stockCode);
        if (snapshot == null) {
            return List.of();
        }
        return snapshot.asks.stream()
                .filter(l -> valid(l) && l.price() <= limitPrice)
                .map(l -> new Level(l.price(), Math.max(0, l.quantity() - snapshot.takenAsk.getOrDefault(l.price(), 0L))))
                .filter(l -> l.available() > 0)
                .toList();
    }

    /**
     * 매도 주문이 지금 가져갈 수 있는 매수 호가 (비싼 것부터, 지정가 이상만)
     */
    public List<Level> bidLevelsDownTo(String stockCode, int limitPrice) {
        Snapshot snapshot = snapshots.get(stockCode);
        if (snapshot == null) {
            return List.of();
        }
        return snapshot.bids.stream()
                .filter(l -> valid(l) && l.price() >= limitPrice)
                .map(l -> new Level(l.price(), Math.max(0, l.quantity() - snapshot.takenBid.getOrDefault(l.price(), 0L))))
                .filter(l -> l.available() > 0)
                .toList();
    }

    /** 매수 체결로 매도 호가를 가져감 */
    public void takeAsk(String stockCode, int price, long quantity) {
        Snapshot snapshot = snapshots.get(stockCode);
        if (snapshot != null) {
            snapshot.takenAsk.merge(price, quantity, Long::sum);
        }
    }

    /** 매도 체결로 매수 호가를 가져감 */
    public void takeBid(String stockCode, int price, long quantity) {
        Snapshot snapshot = snapshots.get(stockCode);
        if (snapshot != null) {
            snapshot.takenBid.merge(price, quantity, Long::sum);
        }
    }

    /**
     * 같은 가격의 실제 대기 물량 (매수 주문이면 매수 호가, 매도 주문이면 매도 호가에서)
     * 그 가격이 호가에 없으면 0 (새 가격을 연 주문은 맨 앞)
     */
    public long restingQuantity(String stockCode, boolean bidSide, int price) {
        Snapshot snapshot = snapshots.get(stockCode);
        if (snapshot == null) {
            return 0;
        }
        List<PriceLevel> levels = bidSide ? snapshot.bids : snapshot.asks;
        return levels.stream()
                .filter(l -> valid(l) && l.price() == price)
                .mapToLong(PriceLevel::quantity)
                .findFirst()
                .orElse(0L);
    }

    public boolean hasSnapshot(String stockCode) {
        return snapshots.containsKey(stockCode);
    }

    private static boolean valid(PriceLevel level) {
        return level != null && level.price() != null && level.quantity() != null
                && level.price() > 0 && level.quantity() > 0;
    }
}
