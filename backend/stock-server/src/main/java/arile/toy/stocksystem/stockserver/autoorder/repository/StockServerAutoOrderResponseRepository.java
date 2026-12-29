package arile.toy.stocksystem.stockserver.autoorder.repository;

import arile.toy.stocksystem.stockserver.autoorder.dto.StockServerAutoOrderResponseMessage;

public interface StockServerAutoOrderResponseRepository {
    void save(StockServerAutoOrderResponseMessage stockServerAutoOrderResponseMessage);
    void delete(String username, Long autoOrderId);

    /**
     * DB 기준으로 캐시를 다시 맞춤 (내 담당 종목만).
     * @return 지운 낡은 항목 수
     */
    int rebuild(java.util.Collection<String> myStockCodes, java.util.List<StockServerAutoOrderResponseMessage> open);
}
