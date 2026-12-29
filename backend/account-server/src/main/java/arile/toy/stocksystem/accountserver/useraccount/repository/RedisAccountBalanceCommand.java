package arile.toy.stocksystem.accountserver.useraccount.repository;

import arile.toy.stocksystem.accountserver.trade.AppliedTradeKey;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class RedisAccountBalanceCommand implements AccountBalanceCommand {

    private final StringRedisTemplate redisTemplate;
    private final DefaultRedisScript<Long> reserveCashScript;
    private final DefaultRedisScript<Long> refundCashScript;
    private final DefaultRedisScript<Long> reserveStockScript;
    private final DefaultRedisScript<Long> refundStockScript;
    private final DefaultRedisScript<Long> settleLeverageBuyScript;
    private final DefaultRedisScript<Long> creditAvailableCashScript;
    private final DefaultRedisScript<Long> debitAvailableCashScript;
    private final DefaultRedisScript<Long> voidCashReservationScript;
    private final DefaultRedisScript<Long> voidStockReservationScript;

    public boolean reserveCash(String username, long amount) {
        return execute(reserveCashScript, username, amount);
    }

    public boolean refundReservedCash(String username, long amount) {
        return execute(refundCashScript, username, amount);
    }

    public boolean reserveStock(String username, String stockCode, int quantity) {
        return execute(reserveStockScript, username, quantity, stockCode);
    }

    public boolean refundReservedStock(String username, String stockCode, int quantity) {
        return execute(refundStockScript, username, quantity, stockCode);
    }

    public boolean settleLeverageBuy(String username, long reservedDecrease, long availableIncrease) {
        Long result = redisTemplate.execute(
                settleLeverageBuyScript,
                List.of(key(username)),
                String.valueOf(reservedDecrease),
                String.valueOf(availableIncrease)
        );
        return result != null && result == 1L;
    }

    public boolean creditAvailableCash(String username, long amount) {
        Long result = redisTemplate.execute(
                creditAvailableCashScript,
                List.of(key(username)),
                String.valueOf(amount)
        );
        return result != null && result == 1L;
    }

    @Override
    public boolean debitAvailableCash(String username, long amount) {
        Long result = redisTemplate.execute(
                debitAvailableCashScript, List.of(key(username)), String.valueOf(amount));
        return result != null && result == 1L;
    }

    // 반영 표시 키를 KEYS[2] 로 넘겨 Lua 가 한 번만 반영 (이미 반영된 키면 2 반환 → 성공으로 취급)
    @Override
    public boolean settleLeverageBuy(String username, long reservedDecrease, long availableIncrease, String appliedKey) {
        Long result = redisTemplate.execute(
                settleLeverageBuyScript,
                List.of(key(username), appliedKey),
                String.valueOf(reservedDecrease),
                String.valueOf(availableIncrease),
                String.valueOf(AppliedTradeKey.TTL_SECONDS)
        );
        return isApplied(result);
    }

    @Override
    public boolean creditAvailableCash(String username, long amount, String appliedKey) {
        Long result = redisTemplate.execute(
                creditAvailableCashScript,
                List.of(key(username), appliedKey),
                String.valueOf(amount),
                String.valueOf(AppliedTradeKey.TTL_SECONDS)
        );
        return isApplied(result);
    }

    @Override
    public boolean debitAvailableCash(String username, long amount, String appliedKey) {
        Long result = redisTemplate.execute(
                debitAvailableCashScript,
                List.of(key(username), appliedKey),
                String.valueOf(amount),
                String.valueOf(AppliedTradeKey.TTL_SECONDS)
        );
        return isApplied(result);
    }

    // ---------------------------------------------------------------- requestId 멱등 버전

    @Override
    public boolean reserveCash(String username, long amount, String requestId) {
        if (requestId == null) {
            return reserveCash(username, amount);
        }
        return executeWithRequest(reserveCashScript, username, requestId, String.valueOf(amount));
    }

    @Override
    public boolean refundReservedCash(String username, long amount, String requestId) {
        return refundReservedCash(username, amount, requestId, null);
    }

    // 반환 3(정산 이전 예약 → 할 일 없음)도 처리 완료로 봄
    @Override
    public boolean refundReservedCash(String username, long amount, String requestId, Long reservedAtMillis) {
        if (requestId == null) {
            return refundReservedCash(username, amount);
        }
        Long result = executeWithRequestRaw(refundCashScript, username, requestId, reservedAtMillis,
                String.valueOf(amount));
        return isRefundDone(result);
    }

    @Override
    public boolean reserveStock(String username, String stockCode, int quantity, String requestId) {
        if (requestId == null) {
            return reserveStock(username, stockCode, quantity);
        }
        return executeWithRequest(reserveStockScript, username, requestId, String.valueOf(quantity), stockCode);
    }

    @Override
    public boolean refundReservedStock(String username, String stockCode, int quantity, String requestId) {
        return refundReservedStock(username, stockCode, quantity, requestId, null);
    }

    @Override
    public boolean refundReservedStock(String username, String stockCode, int quantity, String requestId,
                                       Long reservedAtMillis) {
        if (requestId == null) {
            return refundReservedStock(username, stockCode, quantity);
        }
        Long result = executeWithRequestRaw(refundStockScript, username, requestId, reservedAtMillis,
                String.valueOf(quantity), stockCode);
        return isRefundDone(result);
    }

    @Override
    public Boolean findRequestResult(String requestId) {
        if (requestId == null) {
            return null;
        }
        String value = redisTemplate.opsForValue().get(AccountRequestKey.of(requestId));
        return value == null ? null : "1".equals(value);
    }

    @Override
    public boolean voidCashReservation(String username, long amount, String requestId) {
        return voidCashReservation(username, amount, requestId, null);
    }

    @Override
    public boolean voidCashReservation(String username, long amount, String requestId, Long reservedAtMillis) {
        Long result = redisTemplate.execute(
                voidCashReservationScript,
                List.of(key(username), AccountRequestKey.of(requestId), AccountRequestKey.voidOf(requestId)),
                (Object[]) withOptional(reservedAtMillis,
                        String.valueOf(amount), String.valueOf(AccountRequestKey.TTL_SECONDS)));
        return result != null && result >= 1L;
    }

    @Override
    public boolean voidStockReservation(String username, String stockCode, int quantity, String requestId) {
        return voidStockReservation(username, stockCode, quantity, requestId, null);
    }

    @Override
    public boolean voidStockReservation(String username, String stockCode, int quantity, String requestId,
                                        Long reservedAtMillis) {
        Long result = redisTemplate.execute(
                voidStockReservationScript,
                List.of(key(username), AccountRequestKey.of(requestId), AccountRequestKey.voidOf(requestId)),
                (Object[]) withOptional(reservedAtMillis,
                        String.valueOf(quantity), stockCode, String.valueOf(AccountRequestKey.TTL_SECONDS)));
        return result != null && result >= 1L;
    }

    /** KEYS = [계좌, 요청 결과 키], ARGV = [args..., TTL] */
    private boolean executeWithRequest(DefaultRedisScript<Long> script, String username, String requestId, String... args) {
        Long result = executeWithRequestRaw(script, username, requestId, null, args);
        return result != null && result == 1L;
    }

    /** KEYS = [계좌, 요청 결과 키], ARGV = [args..., TTL, (예약 시각 — 있을 때만)] */
    private Long executeWithRequestRaw(DefaultRedisScript<Long> script, String username, String requestId,
                                       Long reservedAtMillis, String... args) {
        String[] argv = new String[args.length + (reservedAtMillis == null ? 1 : 2)];
        System.arraycopy(args, 0, argv, 0, args.length);
        argv[args.length] = String.valueOf(AccountRequestKey.TTL_SECONDS);
        if (reservedAtMillis != null) {
            argv[args.length + 1] = String.valueOf(reservedAtMillis);
        }
        return redisTemplate.execute(script, List.of(key(username), AccountRequestKey.of(requestId)), (Object[]) argv);
    }

    /** 무효화 스크립트용: 고정 인자 뒤에 예약 시각을 붙임 (없으면 그대로) */
    private static String[] withOptional(Long reservedAtMillis, String... args) {
        if (reservedAtMillis == null) {
            return args;
        }
        String[] result = new String[args.length + 1];
        System.arraycopy(args, 0, result, 0, args.length);
        result[args.length] = String.valueOf(reservedAtMillis);
        return result;
    }

    /** 환불 결과: 1 = 환불함, 3 = 정산 이전 예약이라 할 일 없음 → 둘 다 처리 완료 */
    private static boolean isRefundDone(Long result) {
        return result != null && (result == 1L || result == 3L);
    }

    private static boolean isApplied(Long result) {
        return result != null && (result == 1L || result == 2L);
    }

    private boolean execute(DefaultRedisScript<Long> script, String username, int quantity, String stockCode) {
        Long result = redisTemplate.execute(
                script, List.of(key(username)), String.valueOf(quantity), stockCode);
        return result != null && result == 1L;
    }

    private boolean execute(DefaultRedisScript<Long> script, String username, long amount) {
        Long result = redisTemplate.execute(
                script, List.of(key(username)), String.valueOf(amount));
        return result != null && result == 1L;
    }

    private String key(String username) {
        return "account:" + username;
    }
}
