package arile.toy.stocksystem.stockserver.trailingstop.repository;

import arile.toy.stocksystem.stockserver.common.cache.ResponseCacheSupport;
import arile.toy.stocksystem.stockserver.trailingstop.dto.StockServerTrailingStopResponseMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class StockServerRedisTrailingStopResponseRepository implements StockServerTrailingStopResponseRepository {

    private static final String KEY_PREFIX = "user:trailing:stop:";

    private final RedisTemplate<String, StockServerTrailingStopResponseMessage> redisTemplate;

    // 키 TTL(하루)
    public void save(StockServerTrailingStopResponseMessage message) {
        ResponseCacheSupport.put(redisTemplate, key(message.username()), message.trailingStopId().toString(), message,
                ResponseCacheSupport.DAY_ITEM_TTL);
    }

    public void update(String username, Long trailingStopId, StockServerTrailingStopResponseMessage newValue) {
        ResponseCacheSupport.put(redisTemplate, key(username), trailingStopId.toString(), newValue,
                ResponseCacheSupport.DAY_ITEM_TTL);
    }

    public void delete(String username, Long trailingStopId) {
        redisTemplate.opsForHash().delete(key(username), trailingStopId.toString());
    }

    private String key(String username) {
        return KEY_PREFIX + username;
    }

    @Override
    public int rebuild(java.util.Collection<String> myStockCodes, java.util.List<StockServerTrailingStopResponseMessage> open) {
        return ResponseCacheSupport.rebuild(redisTemplate, KEY_PREFIX, myStockCodes, open,
                StockServerTrailingStopResponseMessage::username, m -> m.trailingStopId().toString(),
                StockServerTrailingStopResponseMessage::stockCode, ResponseCacheSupport.DAY_ITEM_TTL);
    }
}
