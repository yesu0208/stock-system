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
