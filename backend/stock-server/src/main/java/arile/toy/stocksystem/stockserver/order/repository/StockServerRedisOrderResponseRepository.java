package arile.toy.stocksystem.stockserver.order.repository;

import arile.toy.stocksystem.stockserver.common.cache.ResponseCacheSupport;
import arile.toy.stocksystem.stockserver.order.dto.StockServerOrderResponseMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class StockServerRedisOrderResponseRepository implements StockServerOrderResponseRepository {

    private static final String KEY_PREFIX = "user:order:";

    private final RedisTemplate<String, StockServerOrderResponseMessage> redisTemplate;

    // 키 TTL(하루): 주문은 당일 유효 → 삭제가 실패해 남은 항목도 다음 날 사라짐
    public void save(StockServerOrderResponseMessage stockServerOrderResponseMessage) {
        ResponseCacheSupport.put(redisTemplate, key(stockServerOrderResponseMessage.username()),
                stockServerOrderResponseMessage.orderId().toString(), stockServerOrderResponseMessage,
                ResponseCacheSupport.DAY_ITEM_TTL);
    }

    public void delete(String username, Long orderId) {
        redisTemplate.opsForHash().delete(key(username), orderId.toString());
    }


    public void update(String username, Long orderId, StockServerOrderResponseMessage newValue) {
        ResponseCacheSupport.put(redisTemplate, key(username), orderId.toString(), newValue, ResponseCacheSupport.DAY_ITEM_TTL);
    }

    private String key(String username) {
        return KEY_PREFIX + username;
    }

    @Override
    public int rebuild(java.util.Collection<String> myStockCodes, java.util.List<StockServerOrderResponseMessage> open) {
        return ResponseCacheSupport.rebuild(redisTemplate, KEY_PREFIX, myStockCodes, open,
                StockServerOrderResponseMessage::username, m -> m.orderId().toString(),
                StockServerOrderResponseMessage::stockCode, ResponseCacheSupport.DAY_ITEM_TTL);
    }
}
