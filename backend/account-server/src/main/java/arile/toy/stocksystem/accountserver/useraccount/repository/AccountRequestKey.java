package arile.toy.stocksystem.accountserver.useraccount.repository;

/**
 * 예약·환불 요청 결과 키
 *
 * stock-server 는 예약·환불을 HTTP 로 요청하는데, 응답이 타임아웃되면 실제로는 반영됐는지 알 수 없다.
 * 요청마다 고유한 requestId 를 붙이고 account-server 가 그 결과(1/0)를 기억해 두면,
 * 같은 requestId 로 다시 요청해도 두 번 반영되지 않고 처음 결과를 그대로 돌려받는다 (FIX 의 ClOrdID 와 같은 생각).
 */
public final class AccountRequestKey {

    /** 결과 보관 기간: 재시도·무효화 요청이 늦게 와도 충분하도록 7일 */
    public static final long TTL_SECONDS = 7L * 24 * 60 * 60;

    private AccountRequestKey() {
    }

    public static String of(String requestId) {
        return "account:req:" + requestId;
    }

    /** 결과를 모르는 예약을 무효화했다는 표시 */
    public static String voidOf(String requestId) {
        return "account:req:" + requestId + ":void";
    }
}
