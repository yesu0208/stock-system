package arile.toy.stocksystem.stockserver.common.cache;

import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ScanOptions;

import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 사용자별 응답 캐시(user:order:{username} 등, 해시 field = 항목 ID) 공통 처리
 *
 * - 당일 유효 항목(주문·자동주문·트레일링 스탑·OTOCO)의 캐시는 키에 TTL(하루)을 걸어 지운 기록이 빠져도 다음 날 사라지게 함
 * - rebuild: DB 기준으로 다시 맞춤. 같은 사용자 해시를 두 그룹(A·B)이 함께 쓰므로, 내 담당 종목의 항목만 고치고 지움
 */
public final class ResponseCacheSupport {

    /** 당일 유효 항목 캐시 TTL */
    public static final Duration DAY_ITEM_TTL = Duration.ofDays(1);

    private ResponseCacheSupport() {
    }

    /**
     * @param open     DB 기준 열린 항목 (내 담당 종목만)
     * @param ttl      키 TTL (null 이면 만료 없음 — 날짜를 넘겨 유지되는 알림 등)
     * @return 지운 낡은 항목 수
     */
    public static <M> int rebuild(RedisTemplate<String, M> template, String keyPrefix,
                                  Collection<String> myStockCodes, List<M> open,
                                  Function<M, String> usernameOf, Function<M, String> idOf, Function<M, String> stockCodeOf,
                                  Duration ttl) {
        Set<String> stockCodes = new HashSet<>(myStockCodes);

        Map<String, Set<String>> openIdsByKey = new HashMap<>();
        for (M message : open) {
            openIdsByKey.computeIfAbsent(keyPrefix + usernameOf.apply(message), k -> new HashSet<>()).add(idOf.apply(message));
        }

        // 1) 낡은 항목 제거: 내 종목인데 DB 에서는 열려 있지 않은 것 (삭제 실패로 남은 것)
        int removed = 0;
        try (Cursor<String> keys = template.scan(ScanOptions.scanOptions().match(keyPrefix + "*").count(500).build())) {
            while (keys.hasNext()) {
                String key = keys.next();
                Map<Object, Object> entries = template.opsForHash().entries(key);
                Set<String> openIds = openIdsByKey.getOrDefault(key, Set.of());
                for (Map.Entry<Object, Object> entry : entries.entrySet()) {
                    @SuppressWarnings("unchecked")
                    M cached = (M) entry.getValue();
                    if (cached == null || !stockCodes.contains(stockCodeOf.apply(cached))) {
                        continue;
                    }
                    String id = entry.getKey().toString();
                    if (!openIds.contains(id)) {
                        template.opsForHash().delete(key, id);
                        removed++;
                    }
                }
            }
        }

        // 2) 빠진 항목 다시 쓰기 (같은 값이면 덮어써도 무해)
        for (M message : open) {
            String key = keyPrefix + usernameOf.apply(message);
            template.opsForHash().put(key, idOf.apply(message), message);
            if (ttl != null) {
                template.expire(key, ttl);
            }
        }
        return removed;
    }

    /** 항목을 쓰고 키 TTL 을 갱신 */
    public static <M> void put(RedisTemplate<String, M> template, String key, String field, M message, Duration ttl) {
        template.opsForHash().put(key, field, message);
        if (ttl != null) {
            template.expire(key, ttl);
        }
    }
}
