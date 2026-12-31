package arile.toy.stocksystem.bffserver.stockinfo.repository;

import arile.toy.stocksystem.bffserver.stockinfo.dto.MarketMainResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;

@Repository
@RequiredArgsConstructor
@Slf4j
public class MarketMainSnapshotRepository {

    private static final String SNAPSHOT_KEY = "market:main:snapshot";
    private static final Duration TTL = Duration.ofMinutes(10);   // 장 밖에는 5분마다 갱신 → 그보다 길게

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public void save(MarketMainResponse response) {
        try {
            String json = objectMapper.writeValueAsString(response);
            redisTemplate.opsForValue().set(SNAPSHOT_KEY, json, TTL);
        } catch (Exception e) {
            log.warn("MarketMainSnapshot 캐시 저장 실패", e);
        }
    }

    public MarketMainResponse getLatest() {
        try {
            String cached = redisTemplate.opsForValue().get(SNAPSHOT_KEY);
            if (cached == null) return null;

            return objectMapper.readValue(cached, MarketMainResponse.class);
        } catch (Exception e) {
            log.warn("MarketMainSnapshot 캐시 조회 실패", e);
            return null;
        }
    }
}
