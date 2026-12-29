package arile.toy.stocksystem.stockserver.autoorder.repository;

import arile.toy.stocksystem.stockserver.common.cache.ResponseCacheSupport;
import arile.toy.stocksystem.stockserver.autoorder.dto.StockServerAutoOrderResponseMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class StockServerRedisAutoOrderResponseRepository implements StockServerAutoOrderResponseRepository {

    private static final String KEY_PREFIX = "user:auto:order:";

    private final RedisTemplate<String, StockServerAutoOrderResponseMessage> redisTemplate;

    // 키 TTL(하루)
    public void save(StockServerAutoOrderResponseMessage stockServerAutoOrderResponseMessage) {
        ResponseCacheSupport.put(redisTemplate, key(stockServerAutoOrderResponseMessage.username()),
                stockServerAutoOrderResponseMessage.autoOrderId().toString(), stockServerAutoOrderResponseMessage,
                ResponseCacheSupport.DAY_ITEM_TTL);
    }

    public void delete(String username, Long autoOrderId) {
        redisTemplate.opsForHash().delete(key(username), autoOrderId.toString());
    }

    private String key(String username) {
        return KEY_PREFIX + username;
    }

    @Override
    public int rebuild(java.util.Collection<String> myStockCodes, java.util.List<StockServerAutoOrderResponseMessage> open) {
        return ResponseCacheSupport.rebuild(redisTemplate, KEY_PREFIX, myStockCodes, open,
                StockServerAutoOrderResponseMessage::username, m -> m.autoOrderId().toString(),
                StockServerAutoOrderResponseMessage::stockCode, ResponseCacheSupport.DAY_ITEM_TTL);
    }
}
