package arile.toy.stocksystem.accountserver.useraccount.repository;

import arile.toy.stocksystem.accountserver.useraccount.dto.StockInfo;
import arile.toy.stocksystem.accountserver.useraccount.dto.UserAccountMessage;

import java.util.Map;

public interface UserAccountRedisRepository {
    void save(String username, UserAccountMessage account);
    void saveStocks(String username, Map<String, StockInfo> stocks);
    UserAccountMessage findByUsername(String username);
    Long getAvailableCash(String username);
    Long getReservedCash(String username);
    Map<String, StockInfo> getStocks(String username);
    void updateAccountAfterClose(String username, Long availableCash);
    void saveAccountStatus(String username, String accountStatus);
    String getAccountStatus(String username);

    /** 장 마감 정산 시각(epoch ms) 기록 — 이 시각 이전에 잡힌 예약의 늦은 환불은 무시됨 */
    void markSettled(String username, long settledAtMillis);

    /** 마지막 정산 시각 (없으면 null) */
    Long getSettledAt(String username);

    /** 계좌 상태 필드 그대로 (없으면 null — getAccountStatus 는 없을 때 NORMAL 로 채움) */
    String findAccountStatus(String username);
}
