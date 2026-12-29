package arile.toy.stocksystem.stockserver.trailingstop.repository;

import arile.toy.stocksystem.stockserver.trailingstop.dto.StockServerTrailingStopResponseMessage;

public interface StockServerTrailingStopResponseRepository {
    void save(StockServerTrailingStopResponseMessage message);
    void update(String username, Long trailingStopId, StockServerTrailingStopResponseMessage newValue);
    void delete(String username, Long trailingStopId);

    /**
     * DB 기준으로 캐시를 다시 맞춤 (내 담당 종목만).
     * @return 지운 낡은 항목 수
     */
    int rebuild(java.util.Collection<String> myStockCodes, java.util.List<StockServerTrailingStopResponseMessage> open);
}
