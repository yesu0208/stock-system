package arile.toy.stocksystem.stockserver.alert.repository;

import arile.toy.stocksystem.stockserver.common.cache.ResponseCacheSupport;
import arile.toy.stocksystem.stockserver.alert.dto.StockServerAlertResponseMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class StockServerRedisAlertResponseRepository implements StockServerAlertResponseRepository {

    private static final String KEY_PREFIX = "user:alert:";

    private final RedisTemplate<String, StockServerAlertResponseMessage> redisTemplate;

    public void save(StockServerAlertResponseMessage stockServerAlertResponseMessage) {
        redisTemplate.opsForHash()
                .put(key(stockServerAlertResponseMessage.username()), stockServerAlertResponseMessage.alertId().toString(), stockServerAlertResponseMessage);
    }

    public void delete(String username, Long alertId) {
        redisTemplate.opsForHash().delete(key(username), alertId.toString());
    }

    private String key(String username) {
        return KEY_PREFIX + username;
    }

    // 알림은 날짜를 넘겨 유지되므로 TTL 없이 다시 맞추기만 함
    @Override
    public int rebuild(java.util.Collection<String> myStockCodes, java.util.List<StockServerAlertResponseMessage> open) {
        return ResponseCacheSupport.rebuild(redisTemplate, KEY_PREFIX, myStockCodes, open,
                StockServerAlertResponseMessage::username, m -> m.alertId().toString(),
                StockServerAlertResponseMessage::stockCode, null);
    }
}
