package arile.toy.stocksystem.stockserver.trade.outbox.service;

import arile.toy.stocksystem.stockserver.trade.outbox.entity.TradeOutboxEntity;
import arile.toy.stocksystem.stockserver.trade.outbox.repository.TradeOutboxRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
@Slf4j
public class TradeOutboxPublisher {

    private final TradeOutboxRepository tradeOutboxRepository;
    private final RedisTemplate<String, Object> streamRedisTemplate;

    @Value("${redis.streams.trade-executed.key}")
    private String streamKey;

    // 자기 그룹이 만든 이벤트만 발행
    @Value("${server.group:A}")
    private String serverGroup;

    private MeterRegistry meterRegistry = Metrics.globalRegistry;

    @Autowired
    public void setMeterRegistry(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Scheduled(fixedDelay = 200)
    @Transactional
    public void publishPending() {

        // 그룹별로 잠그고 가져와 A·B 중복 발행 제거
        List<TradeOutboxEntity> pendingEvents = tradeOutboxRepository.lockPendingForGroup(serverGroup);

        if (pendingEvents.isEmpty()) {
            return;
        }

        meterRegistry.summary("outbox.publish.batch.size").record(pendingEvents.size());
        Timer.Sample sample = Timer.start(meterRegistry);

        for (TradeOutboxEntity outbox : pendingEvents) {
            try {
                Map<String, Object> payload = Map.of(
                        "type", outbox.getEventType(),
                        "payload", outbox.getPayload()
                );

                streamRedisTemplate.opsForStream().add(
                        StreamRecords.mapBacked(payload)
                                .withStreamKey(streamKey)
                );

                outbox.markPublished();

                log.info("Trade outbox event published. outboxId={}", outbox.getOutboxId());

            } catch (Exception e) {
                // 발행 실패 시 이후 건은 보내지 않고 중단: 체결 순서(예: 매수 → 같은 종목 매도)가
                // 뒤바뀌어 account-server에 도착하지 않도록, 다음 폴링 주기에 실패한 건부터 순서대로 재시도
                log.error("Failed to publish trade outbox event. Stop publishing until next poll. outboxId={}",
                        outbox.getOutboxId(), e);
                break;
            }
        }

        tradeOutboxRepository.saveAll(pendingEvents);

        sample.stop(Timer.builder("outbox.publish")
                .publishPercentileHistogram()
                .register(meterRegistry));
    }
}
