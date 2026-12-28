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
        if (requestId == null) {
            return refundReservedCash(username, amount);
        }
        return executeWithRequest(refundCashScript, username, requestId, String.valueOf(amount));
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
        if (requestId == null) {
            return refundReservedStock(username, stockCode, quantity);
        }
        return executeWithRequest(refundStockScript, username, requestId, String.valueOf(quantity), stockCode);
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
        Long result = redisTemplate.execute(
                voidCashReservationScript,
                List.of(key(username), AccountRequestKey.of(requestId), AccountRequestKey.voidOf(requestId)),
                String.valueOf(amount), String.valueOf(AccountRequestKey.TTL_SECONDS));
        return result != null && result >= 1L;
    }

    @Override
    public boolean voidStockReservation(String username, String stockCode, int quantity, String requestId) {
        Long result = redisTemplate.execute(
                voidStockReservationScript,
                List.of(key(username), AccountRequestKey.of(requestId), AccountRequestKey.voidOf(requestId)),
                String.valueOf(quantity), stockCode, String.valueOf(AccountRequestKey.TTL_SECONDS));
        return result != null && result >= 1L;
    }

    /** KEYS = [계좌, 요청 결과 키], ARGV = [args..., TTL] */
    private boolean executeWithRequest(DefaultRedisScript<Long> script, String username, String requestId, String... args) {
        String[] argv = new String[args.length + 1];
        System.arraycopy(args, 0, argv, 0, args.length);
        argv[args.length] = String.valueOf(AccountRequestKey.TTL_SECONDS);
        Long result = redisTemplate.execute(script, List.of(key(username), AccountRequestKey.of(requestId)), (Object[]) argv);
        return result != null && result == 1L;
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
