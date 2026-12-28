package arile.toy.stocksystem.accountserver.trade;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class RedisTradeCommand implements TradeCommand {

    /** Lua 반환값: 반영함 */
    static final long APPLIED = 1L;
    /** Lua 반환값: 이미 반영된 체결(재시도) — 성공으로 취급 */
    static final long ALREADY_APPLIED = 2L;

    private final StringRedisTemplate redisTemplate;
    private final DefaultRedisScript<Long> buyTradeScript;
    private final DefaultRedisScript<Long> sellTradeScript;

    @Override
    public boolean applyBuyTrade(
            String username, String stockCode, int totalQuantity,
            long totalAmount, long totalCostAmount,
            int executedQuantity, long reservedDecrease, long availableIncrease,
            String appliedKey
    ) {
        // ARGV 순서는 AccountLuaConfig.buyTradeScript 주석과 같음
        Long result = redisTemplate.execute(
                buyTradeScript,
                List.of(key(username), appliedKey),
                String.valueOf(totalQuantity), String.valueOf(totalAmount), String.valueOf(totalCostAmount), stockCode,
                String.valueOf(executedQuantity), String.valueOf(reservedDecrease), String.valueOf(availableIncrease),
                String.valueOf(AppliedTradeKey.TTL_SECONDS)
        );
        return isApplied(result);
    }

    @Override
    public boolean applySellTrade(
            String username, String stockCode, int totalQuantity,
            long totalAmount, long totalCostAmount, long netCashCredit,
            String appliedKey
    ) {
        // ARGV 순서는 AccountLuaConfig.sellTradeScript 주석과 같음
        Long result = redisTemplate.execute(
                sellTradeScript,
                List.of(key(username), appliedKey),
                String.valueOf(totalQuantity), String.valueOf(totalAmount), String.valueOf(totalCostAmount), stockCode,
                String.valueOf(netCashCredit), String.valueOf(AppliedTradeKey.TTL_SECONDS)
        );
        return isApplied(result);
    }

    static boolean isApplied(Long result) {
        return result != null && (result == APPLIED || result == ALREADY_APPLIED);
    }

    private String key(String username) {
        return "account:" + username;
    }
}
