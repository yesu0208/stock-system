package arile.toy.stocksystem.accountserver.trade;

/**
 * Redis 반영 표시 키
 *
 * 체결 반영은 DB 트랜잭션 안에서 Redis Lua 를 먼저 실행한다. DB 커밋이 실패하면 applied_trades 도 함께 롤백되므로
 * 재시도 때 DB 쪽 중복 검사로는 Redis 이중 반영을 막을 수 없다. 그래서 Lua 스크립트가 이 키를 보고
 * 같은 체결(같은 작업)을 한 번만 반영한다.
 */
public final class AppliedTradeKey {

    /** 표시 키 보관 기간: 스트림 재시도·DLQ 수동 재처리 기간보다 넉넉하게 7일 */
    public static final long TTL_SECONDS = 7L * 24 * 60 * 60;

    private AppliedTradeKey() {
    }

    /** 체결 반영 표시 키 (applied_trades 의 유니크 키와 같은 조합: 종목코드 + tradeId) */
    public static String ofTrade(String stockCode, Long tradeId) {
        return "account:applied:trade:" + stockCode + ":" + tradeId;
    }

    /** 체결 외 일회성 반영(이자 청구, 강제 청산 등) 표시 키 */
    public static String ofOperation(String operation, String id) {
        return "account:applied:" + operation + ":" + id;
    }
}
