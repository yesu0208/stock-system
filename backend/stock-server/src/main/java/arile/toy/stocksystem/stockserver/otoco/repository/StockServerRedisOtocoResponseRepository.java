package arile.toy.stocksystem.stockserver.otoco.repository;

import arile.toy.stocksystem.stockserver.common.cache.ResponseCacheSupport;
import arile.toy.stocksystem.stockserver.otoco.dto.StockServerOtocoResponseMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class StockServerRedisOtocoResponseRepository implements StockServerOtocoResponseRepository {

    private static final String KEY_PREFIX = "user:otoco:";

    private final RedisTemplate<String, StockServerOtocoResponseMessage> redisTemplate;

    // 키 TTL(하루)
    public void save(StockServerOtocoResponseMessage message) {
        ResponseCacheSupport.put(redisTemplate, key(message.username()), message.otocoId().toString(), message,
                ResponseCacheSupport.DAY_ITEM_TTL);
    }

    public void update(String username, Long otocoId, StockServerOtocoResponseMessage newValue) {
        ResponseCacheSupport.put(redisTemplate, key(username), otocoId.toString(), newValue, ResponseCacheSupport.DAY_ITEM_TTL);
    }

    public void delete(String username, Long otocoId) {
        redisTemplate.opsForHash().delete(key(username), otocoId.toString());
    }

    private String key(String username) {
        return KEY_PREFIX + username;
    }

    @Override
    public int rebuild(java.util.Collection<String> myStockCodes, java.util.List<StockServerOtocoResponseMessage> open) {
        return ResponseCacheSupport.rebuild(redisTemplate, KEY_PREFIX, myStockCodes, open,
                StockServerOtocoResponseMessage::username, m -> m.otocoId().toString(),
                StockServerOtocoResponseMessage::stockCode, ResponseCacheSupport.DAY_ITEM_TTL);
    }
}
