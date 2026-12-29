package arile.toy.stocksystem.stockserver.otoco.repository;

import arile.toy.stocksystem.stockserver.otoco.dto.StockServerOtocoResponseMessage;

public interface StockServerOtocoResponseRepository {
    void save(StockServerOtocoResponseMessage message);
    void update(String username, Long otocoId, StockServerOtocoResponseMessage newValue);
    void delete(String username, Long otocoId);

    /**
     * DB 기준으로 캐시를 다시 맞춤 (내 담당 종목만).
     * @return 지운 낡은 항목 수
     */
    int rebuild(java.util.Collection<String> myStockCodes, java.util.List<StockServerOtocoResponseMessage> open);
}
