package arile.toy.stocksystem.bffserver.common.stream;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.DataType;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamInfo;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Redis 스트림 정리 (5분마다)
 * 모든 서버가 같은 Redis 를 쓰므로 bff 한 곳에서 처리하고, 스트림 키는 SCAN TYPE stream 으로 찾음 (새 스트림·DLQ 도 자동 포함)
 *  - 소비자 그룹이 있는 스트림: 모든 그룹이 처리한 레코드만 지움 (XTRIM MINID ~ 안전선)
 *    안전선 = 그룹마다 가장 오래된 미확인(pending) 레코드, 없으면 마지막으로 넘겨준 레코드 → 그룹이 여럿이면 가장 앞선 값
 *    → 아직 읽지 않았거나 재시도할 레코드는 남음
 *  - 그룹이 없는 스트림(DLQ): 최근 dlq-max-len 건만 남김 (XTRIM MAXLEN ~)
 *  - 비상 상한: 그래도 emergency-max-len 을 넘으면(소비자가 멈춰 쌓이는 중) MAXLEN ~ 으로 자르고 오류 로그·지표
 *    Redis 가 noeviction 이라 메모리가 차면 주문·체결 쓰기가 모두 실패하므로, 오래된 미처리 레코드를 잃는 쪽을 택함
 * 지표: redis.stream.length·redis.stream.lag(스트림별, lag 는 그룹 중 가장 큰 값), redis.stream.trimmed, redis.stream.emergency.trimmed
 */
@Slf4j
@Component
public class StreamTrimJob {

    private final StringRedisTemplate redisTemplate;
    private final long dlqMaxLen;
    private final long emergencyMaxLen;
    private final MeterRegistry meterRegistry;

    private final Map<String, AtomicLong> lengths = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> lags = new ConcurrentHashMap<>();

    public StreamTrimJob(StringRedisTemplate redisTemplate,
                         @Value("${stream-trim.dlq-max-len:10000}") long dlqMaxLen,
                         @Value("${stream-trim.emergency-max-len:200000}") long emergencyMaxLen,
                         ObjectProvider<MeterRegistry> meterRegistry) {
        this.redisTemplate = redisTemplate;
        this.dlqMaxLen = dlqMaxLen;
        this.emergencyMaxLen = emergencyMaxLen;
        this.meterRegistry = meterRegistry.getIfAvailable(() -> Metrics.globalRegistry);
    }

    /** @return 이번에 지운 레코드 수 (비상 절단 포함) */
    @Scheduled(initialDelay = 60_000L, fixedDelayString = "${stream-trim.interval-ms:300000}")
    public long trimAll() {
        long total = 0;
        ScanOptions options = ScanOptions.scanOptions().type(DataType.STREAM).count(500).build();
        try (Cursor<String> cursor = redisTemplate.scan(options)) {
            while (cursor.hasNext()) {
                String key = cursor.next();
                try {
                    total += trim(key);
                } catch (RuntimeException e) {
                    log.warn("Stream trim failed. key={}", key, e);
                }
            }
        } catch (RuntimeException e) {
            log.warn("Stream trim scan failed.", e);
        }
        meterRegistry.counter("redis.stream.trimmed").increment(total);
        return total;
    }

    long trim(String key) {
        StreamInfo.XInfoGroups groups = redisTemplate.opsForStream().groups(key);
        long removed;
        long lag = 0;
        if (groups == null || groups.isEmpty()) {
            removed = nullToZero(redisTemplate.opsForStream().trim(key, dlqMaxLen, true));
        } else {
            RecordId safe = null;
            for (StreamInfo.XInfoGroup group : groups) {
                RecordId groupSafe = safePoint(key, group);
                if (groupSafe != null && (safe == null || compare(groupSafe, safe) < 0)) {
                    safe = groupSafe;
                }
                lag = Math.max(lag, lagOf(group));
            }
            removed = safe == null ? 0 : trimMinId(key, safe.getValue());
        }
        if (removed > 0) {
            log.info("Stream trimmed. key={}, removed={}", key, removed);
        }

        long length = nullToZero(redisTemplate.opsForStream().size(key));
        if (length > emergencyMaxLen) {
            long cut = nullToZero(redisTemplate.opsForStream().trim(key, emergencyMaxLen, true));
            log.error("Stream over emergency limit. Unprocessed records may be lost. key={}, length={}, limit~{}, removed={}",
                    key, length, emergencyMaxLen, cut);
            meterRegistry.counter("redis.stream.emergency.trimmed", "stream", key).increment(cut);
            removed += cut;
            length = nullToZero(redisTemplate.opsForStream().size(key));
        }
        gauge(lengths, "redis.stream.length", key).set(length);
        gauge(lags, "redis.stream.lag", key).set(lag);
        return removed;
    }

    /** 그룹이 아직 지우면 안 되는 첫 레코드: 가장 오래된 pending, 없으면 마지막으로 넘겨준 레코드 */
    private RecordId safePoint(String key, StreamInfo.XInfoGroup group) {
        Long pendingCount = group.pendingCount();
        if (pendingCount != null && pendingCount > 0) {
            PendingMessagesSummary summary = redisTemplate.opsForStream().pending(key, group.groupName());
            if (summary != null && summary.minMessageId() != null) {
                return RecordId.of(summary.minMessageId());
            }
        }
        String lastDelivered = group.lastDeliveredId();
        return lastDelivered == null ? null : RecordId.of(lastDelivered);
    }

    /** 아직 그룹에 넘겨주지 않은 레코드 수 (Redis 7 XINFO GROUPS 의 lag, 알 수 없으면 0) */
    private static long lagOf(StreamInfo.XInfoGroup group) {
        Object lag = group.getRaw().get("lag");
        return lag instanceof Number number ? number.longValue() : 0L;
    }

    /** XTRIM key MINID ~ id (Spring Data Redis 에 MINID 가 없어 명령을 직접 보냄) */
    long trimMinId(String key, String minId) {
        Object result = redisTemplate.execute((RedisCallback<Object>) connection -> connection.execute("XTRIM",
                bytes(key), bytes("MINID"), bytes("~"), bytes(minId)));
        return result instanceof Number number ? number.longValue() : 0L;
    }

    private AtomicLong gauge(Map<String, AtomicLong> values, String name, String key) {
        return values.computeIfAbsent(key, k -> {
            AtomicLong value = new AtomicLong();
            Gauge.builder(name, value, AtomicLong::get).tag("stream", k).strongReference(true).register(meterRegistry);
            return value;
        });
    }

    private static int compare(RecordId a, RecordId b) {
        int byTime = Long.compare(a.getTimestamp(), b.getTimestamp());
        return byTime != 0 ? byTime : Long.compare(a.getSequence(), b.getSequence());
    }

    private static long nullToZero(Long value) {
        return value == null ? 0L : value;
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
