package arile.toy.stocksystem.stockserver.order.repository;

import arile.toy.stocksystem.stockserver.order.dto.StockServerOrderResponseMessage;

public interface StockServerOrderResponseRepository {
    void save(StockServerOrderResponseMessage stockServerOrderResponseMessage);
    void delete(String username, Long orderId);
    void update(String username, Long orderId, StockServerOrderResponseMessage newValue);

    /**
     * DB 기준으로 캐시를 다시 맞춤 (내 담당 종목만).
     * @return 지운 낡은 항목 수
     */
    int rebuild(java.util.Collection<String> myStockCodes, java.util.List<StockServerOrderResponseMessage> open);
}
