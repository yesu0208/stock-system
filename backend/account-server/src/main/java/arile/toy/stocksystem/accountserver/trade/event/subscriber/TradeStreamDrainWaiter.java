package arile.toy.stocksystem.accountserver.trade.event.subscriber;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.stream.StreamInfo;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 장 마감 정산 전에 체결 반영 스트림이 다 소비될 때까지 기다림.
 *
 * 정산은 DB 잔고를 기준으로 Redis 를 다시 맞춘다. 그런데 아직 반영되지 않은(pending·미전달) 체결이 있으면
 * DB 가 그 체결만큼 뒤처진 상태로 Redis 를 덮어쓰고, 이후 재시도된 체결은 Redis '반영 완료' 표시 키 때문에
 * Redis 에 다시 반영되지 않아 다음 정산까지 Redis 가 어긋난다. 그래서 정산 직전에 스트림이 비었는지 확인한다.
 *
 * 소진 기준: 컨슈머 그룹이 마지막으로 전달한 ID == 스트림의 마지막 ID, 그리고 pending(전달됐지만 ack 전) 0건
 */
@Slf4j
@Component
public class TradeStreamDrainWaiter {

    private static final long POLL_INTERVAL_MILLIS = 500L;

    private final RedisTemplate<String, Object> streamRedisTemplate;
    private final String streamKey;
    private final String group;

    private MeterRegistry meterRegistry = Metrics.globalRegistry;

    public TradeStreamDrainWaiter(
            RedisTemplate<String, Object> streamRedisTemplate,
            @Value("${redis.streams.trade-executed.key}") String streamKey,
            @Value("${redis.streams.trade-executed.consumer-group}") String group
    ) {
        this.streamRedisTemplate = streamRedisTemplate;
        this.streamKey = streamKey;
        this.group = group;
    }

    @Autowired
    public void setMeterRegistry(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /**
     * @return 시간 안에 비었으면 true. 아니면 false (정산은 그대로 진행 — 어긋남은 다음 정산에서 다시 맞춰짐)
     */
    public boolean awaitDrained(Duration timeout) {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (true) {
            try {
                if (isDrained()) {
                    return true;
                }
            } catch (Exception e) {
                // 스트림·그룹이 아직 없으면(첫 기동 등) 기다릴 것이 없음
                log.warn("Trade stream drain check failed. stream={}, group={}", streamKey, group, e);
                return true;
            }

            if (System.currentTimeMillis() >= deadline) {
                meterRegistry.counter("account.settlement.stream_not_drained").increment();
                log.error("Trade stream not drained before settlement. stream={}, group={}, waited={}",
                        streamKey, group, timeout);
                return false;
            }

            try {
                Thread.sleep(POLL_INTERVAL_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    boolean isDrained() {
        StreamInfo.XInfoStream info = streamRedisTemplate.opsForStream().info(streamKey);
        String lastId = info.lastGeneratedId();

        StreamInfo.XInfoGroups groups = streamRedisTemplate.opsForStream().groups(streamKey);
        for (int i = 0; i < groups.groupCount(); i++) {
            StreamInfo.XInfoGroup g = groups.get(i);
            if (!group.equals(g.groupName())) {
                continue;
            }
            long pending = g.pendingCount() == null ? 0L : g.pendingCount();
            boolean delivered = lastId == null || lastId.equals(g.lastDeliveredId());
            return pending == 0 && delivered;
        }
        // 그룹이 없으면 소비자가 아직 안 붙은 것 → 기다릴 대상이 없음
        return true;
    }
}
