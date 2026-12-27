package arile.toy.stocksystem.common.stream;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Redis Stream 컨슈머 공통 처리 (stock-server · account-server 가 함께 사용)
 * 두 서버가 같은 코드를 써서, 한쪽에서 고친 처리가 다른 쪽에도 그대로 적용된다.
 *
 * - consume: 컨슈머 그룹으로 새 레코드를 읽어 처리하고 ack
 * - 처리 상태 키(processedKeyPrefix + recordId)로 중복 처리 방지 (PROCESSING → DONE)
 * - retry: 일정 시간 pending 인 레코드를 claim 해 재처리, 한도를 넘으면 DLQ 로 이동
 * - 파티션 순서 보장: partitionKey 가 있는 컨슈머는 어떤 레코드가 실패하면 같은 파티션의 뒤 레코드를
 *   처리하지 않고(pending 으로 남김) 재시도 루프가 ID 순서대로 처리한다. 그 파티션의 남은 레코드가 모두 처리돼야
 *   다시 새 레코드를 바로 처리한다. (예: 같은 사용자의 매수 체결 반영이 실패했는데 뒤의 매도 체결이 먼저 반영되는 일 방지)
 * - 컨슈머 이름 고정 + 오래된 빈 컨슈머 정리
 * - 재시작 직후에는 이 이름으로 받아 두고 ack 못 한 레코드(자기 pending)를 ID 순서대로 먼저 처리한 뒤
 *   새 레코드를 읽는다 (이름이 고정이라 가능. 재시작 사이에 같은 사용자의 새 레코드가 먼저 처리되는 일 방지)
 */
public abstract class RedisStreamConsumerSupport {

    static final long RETRY_IDLE_MILLIS = 10_000;
    static final int MAX_RETRY_COUNT = 3;
    static final int BATCH_SIZE = 10;
    static final int RETRY_SCAN_SIZE = 20;
    static final String PROCESSING = "PROCESSING";
    static final String DONE = "DONE";
    /** 이 시간 넘게 아무것도 읽지 않고 pending 도 없는 다른 컨슈머는 지움 */
    static final long DEAD_CONSUMER_IDLE_MILLIS = Duration.ofHours(1).toMillis();
    /** 재시작 복구 시 한 번에 조회할 자기 pending 건수 */
    static final int RECOVERY_PAGE_SIZE = 500;

    protected final Logger log = LoggerFactory.getLogger(getClass());

    protected final RedisTemplate<String, Object> streamRedisTemplate;

    private final String streamKey;
    private final String group;
    private final String eventType;
    private final String consumerName;
    private final String processedKeyPrefix;
    private final String retryKeyPrefix;
    private final String dlqStreamKey;

    private MeterRegistry meterRegistry = Metrics.globalRegistry;

    private ExecutorService workers;

    /** 파티션별 '아직 끝나지 않은 레코드' 수 (실패 + 실패 뒤에 보류된 것). 0 보다 크면 그 파티션은 막힘 */
    private final Map<Object, AtomicInteger> parkedByPartition = new ConcurrentHashMap<>();

    /** 재시작 복구(자기 pending 먼저 처리)를 마쳤는지 */
    private volatile boolean ownPendingRecovered = false;

    // 이 클래스는 빈이 아니라 추상 기반 클래스다. 상속한 @Service·@Component 컨슈머가 빈이 될 때 Spring 이
    // 부모의 이 setter 도 주입한다 (IntelliJ 는 common 모듈에 빈이 없어 경고를 띄우지만 정상 동작).
    // 주입되지 않는 테스트 등에서는 기본값 Metrics.globalRegistry 를 쓴다.
    @Autowired
    public void setMeterRegistry(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /**
     * @param streamKey          읽을 스트림 키
     * @param group              컨슈머 그룹
     * @param eventType          처리할 이벤트 type 값. 다른 type 은 처리 없이 ack
     * @param consumerName       고정 컨슈머 이름 (재시작해도 같아야 자기 pending 을 이어서 처리하고, 죽은 컨슈머가 그룹에 쌓이지 않음)
     * @param processedKeyPrefix 처리 상태 키 접두사
     * @param retryKeyPrefix     재시도 횟수 키 접두사 (스트림마다 달라야 레코드 ID 가 겹쳐도 섞이지 않음)
     * @param dlqStreamKey       재시도 한도 초과 시 옮길 스트림 키
     */
    protected RedisStreamConsumerSupport(RedisTemplate<String, Object> streamRedisTemplate,
                                         String streamKey, String group, String eventType, String consumerName,
                                         String processedKeyPrefix, String retryKeyPrefix, String dlqStreamKey) {
        this.streamRedisTemplate = streamRedisTemplate;
        this.streamKey = streamKey;
        this.group = group;
        this.eventType = eventType;
        this.consumerName = consumerName;
        this.processedKeyPrefix = processedKeyPrefix;
        this.retryKeyPrefix = retryKeyPrefix;
        this.dlqStreamKey = dlqStreamKey;
    }

    /** 레코드 1건을 실제 도메인 처리로 넘긴다. 예외를 던지면 재시도 대상이 된다. */
    protected abstract void handle(MapRecord<String, Object, Object> record);

    /** 처리 대상 이벤트 타입 (레코드의 "type" 필드 값) */
    public String eventType() {
        return eventType;
    }

    /** 중복 처리 방지용 상태 키 접두사 */
    public String processedKeyPrefix() {
        return processedKeyPrefix;
    }

    /** 재시도 한도 초과 시 옮길 DLQ 스트림 키 */
    public String dlqStreamKey() {
        return dlqStreamKey;
    }

    /** 같은 키의 레코드는 순서대로 처리된다. null 이면 순서를 따지지 않음 */
    protected Object partitionKey(MapRecord<String, Object, Object> record) {
        return null;
    }

    protected int workerCount() {
        return 1;
    }

    // ---------------------------------------------------------------- 새 레코드 처리

    @Scheduled(fixedDelay = 100)
    public void consume() {
        if (!ownPendingRecovered && !recoverOwnPending()) {
            return;   // 복구를 못 했으면 새 레코드도 읽지 않음 (순서 보장). 다음 주기에 다시 시도
        }
        while (consumeBatch() == BATCH_SIZE) {
        }
    }

    /**
     * 이 컨슈머 이름으로 전달됐지만 ack 안 된 레코드를 ID 순서대로 다시 처리.
     * 처리하지 못한 것은 파티션을 막아 두고(park) 재시도 루프가 이어서 처리한다.
     *
     * @return 복구를 마쳤으면 true (Redis 오류면 false)
     */
    private boolean recoverOwnPending() {
        try {
            Range<String> range = Range.unbounded();
            while (true) {
                PendingMessages mine = streamRedisTemplate.opsForStream()
                        .pending(streamKey, Consumer.from(group, consumerName), range, RECOVERY_PAGE_SIZE);
                if (mine == null || mine.isEmpty()) {
                    break;
                }

                String lastId = null;
                for (PendingMessage msg : mine) {
                    lastId = msg.getIdAsString();
                    List<MapRecord<String, Object, Object>> found =
                            streamRedisTemplate.opsForStream().range(streamKey, Range.closed(lastId, lastId));
                    if (found == null || found.isEmpty()) {
                        // 스트림에서 잘려 나간 레코드: 처리할 내용이 없으므로 ack 만
                        streamRedisTemplate.opsForStream().acknowledge(streamKey, group, msg.getId());
                        continue;
                    }
                    processPartition(found);
                }

                if (mine.size() < RECOVERY_PAGE_SIZE) {
                    break;
                }
                range = Range.rightUnbounded(Range.Bound.exclusive(lastId));
            }
            ownPendingRecovered = true;
            return true;
        } catch (Exception e) {
            log.error("Own pending recovery failed. stream={}, consumer={}", streamKey, consumerName, e);
            return false;
        }
    }

    private int consumeBatch() {

        List<MapRecord<String, Object, Object>> records =
                streamRedisTemplate.opsForStream().read(
                        Consumer.from(group, consumerName),
                        StreamReadOptions.empty()
                                .count(BATCH_SIZE)
                                .block(Duration.ofMillis(100)),
                        StreamOffset.create(streamKey, ReadOffset.lastConsumed())
                );

        if (records == null || records.isEmpty()) {
            return 0;
        }

        meterRegistry.summary("stream.consume.batch.size", "stream", streamKey)
                .record(records.size());

        if (workerCount() <= 1) {
            processPartition(records);
        } else {
            processInParallel(records);
        }
        return records.size();
    }

    private void processInParallel(List<MapRecord<String, Object, Object>> records) {
        Map<Object, List<MapRecord<String, Object, Object>>> groups = new LinkedHashMap<>();
        for (MapRecord<String, Object, Object> record : records) {
            Object key = partitionKey(record);
            groups.computeIfAbsent(key == null ? "" : key, k -> new ArrayList<>()).add(record);
        }

        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (List<MapRecord<String, Object, Object>> group : groups.values()) {
            futures.add(CompletableFuture.runAsync(() -> processPartition(group), workers()));
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
    }

    /** 한 파티션의 레코드를 순서대로 처리. 막힌 파티션이거나 앞 레코드가 실패하면 뒤 레코드는 보류 */
    private void processPartition(List<MapRecord<String, Object, Object>> records) {
        for (MapRecord<String, Object, Object> record : records) {
            Object key = partitionKey(record);

            if (key != null && isBlocked(key)) {
                // ack 하지 않음 → pending 으로 남아 재시도 루프가 ID 순서대로 처리
                park(key);
                continue;
            }

            boolean ok = processRecord(record);
            if (!ok && key != null) {
                park(key);
            }
        }
    }

    private synchronized ExecutorService workers() {
        if (workers == null) {
            workers = Executors.newFixedThreadPool(workerCount());
        }
        return workers;
    }

    @PreDestroy
    public synchronized void shutdownWorkers() throws InterruptedException {
        if (workers != null) {
            workers.shutdown();
            workers.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    /** @return 끝났으면(처리·건너뜀·중복) true, 실패해서 pending 으로 남으면 false */
    private boolean processRecord(MapRecord<String, Object, Object> record) {
        String recordId = record.getId().getValue();
        // 이번 호출에서 PROCESSING 선점에 성공했는지 / 처리(DONE 기록)까지 끝났는지
        // → 실패 시 "내가 잡은 미완료 PROCESSING"만 지우기 위함 (DONE을 지우면 재시도에서 중복 처리 발생)
        boolean acquired = false;
        boolean done = false;
        try {

            String type = (String) record.getValue().get("type");
            if (!eventType.equals(type)) {
                acknowledge(record);
                return true;
            }

            String status = getStatus(recordId);

            if (DONE.equals(status)) {
                log.warn("Duplicate DONE skip recordId={}", recordId);
                acknowledge(record);
                return true;
            }

            if (PROCESSING.equals(status)) {
                log.warn("Still PROCESSING recordId={}", recordId);
                return false;
            }

            if (!tryStartProcess(recordId)) {
                return false;
            }
            acquired = true;

            recordWaitTime(record);
            Timer.Sample sample = Timer.start(meterRegistry);
            handle(record);
            sample.stop(handleTimer());

            markProcessed(recordId);
            done = true;

            acknowledge(record);
            return true;
        } catch (Exception e) {
            meterRegistry.counter("stream.consume.errors", "stream", streamKey).increment();
            log.error("Failed to process {}", record.getId(), e);
            if (acquired && !done) {
                clearProcessingMark(recordId);
            }
            return done;
        }
    }

    // ---------------------------------------------------------------- 재시도

    @Scheduled(fixedDelay = 1000)
    public void retry() {

        PendingMessages pendingMessages =
                streamRedisTemplate.opsForStream()
                        .pending(streamKey, group, Range.unbounded(), RETRY_SCAN_SIZE);

        if (pendingMessages == null || pendingMessages.isEmpty()) {
            return;
        }

        // 이번 회차에 실패한 파티션: 그 파티션의 뒤 레코드는 이번에 처리하지 않음 (순서 유지)
        Set<Object> failedInThisPass = new HashSet<>();

        for (PendingMessage msg : pendingMessages) {

            if (msg.getElapsedTimeSinceLastDelivery().toMillis() < RETRY_IDLE_MILLIS) {
                continue;
            }

            List<MapRecord<String, Object, Object>> claimed =
                    streamRedisTemplate.opsForStream().claim(
                            streamKey,
                            group,
                            consumerName,
                            Duration.ofMillis(RETRY_IDLE_MILLIS),
                            msg.getId()
                    );

            for (MapRecord<String, Object, Object> record : claimed) {
                Object key = partitionKey(record);
                if (key != null && failedInThisPass.contains(key)) {
                    continue;
                }

                boolean resolved = processRetry(record);

                if (key == null) {
                    continue;
                }
                if (resolved) {
                    unpark(key);
                } else {
                    failedInThisPass.add(key);
                }
            }
        }
    }

    /** @return 끝났으면(처리·중복·DLQ 이동) true, 아직 pending 이면 false */
    private boolean processRetry(MapRecord<String, Object, Object> record) {

        String recordId = record.getId().getValue();
        boolean acquired = false;
        boolean done = false;

        try {
            String type = (String) record.getValue().get("type");
            if (!eventType.equals(type)) {
                acknowledge(record);
                return true;
            }

            String status = getStatus(recordId);

            if (DONE.equals(status)) {
                acknowledge(record);
                return true;
            }

            if (PROCESSING.equals(status)) {
                return false;
            }

            if (!tryStartProcess(recordId)) {
                return false;
            }
            acquired = true;

            handle(record);

            markProcessed(recordId);
            done = true;

            acknowledge(record);

            clearRetryCount(record);
            return true;

        } catch (Exception e) {

            // 처리는 끝났고 후처리(ack 등)만 실패한 경우: 재시도 횟수 증가·DLQ 이동을 하지 않음
            // → 다음 재시도에서 DONE을 보고 ack만 수행
            if (done) {
                log.error("Retry post-processing failed after DONE {}", record.getId(), e);
                return true;
            }

            // 다음 재시도가 PROCESSING 에 막혀 TTL(5분)까지 멈추지 않도록 내가 잡은 표시 해제
            if (acquired) {
                clearProcessingMark(recordId);
            }

            int retryCount = getRetryCount(record);

            if (retryCount >= MAX_RETRY_COUNT) {
                moveToDLQ(record);
                acknowledge(record);
                clearRetryCount(record);
                meterRegistry.counter("stream.dlq.moved", "stream", streamKey).increment();
                log.error("Moved to DLQ after {} retries {}", MAX_RETRY_COUNT, record.getId(), e);
                return true;
            }

            increaseRetryCount(record);
            log.error("Retry failed {}", record.getId(), e);
            return false;
        }
    }

    // ---------------------------------------------------------------- 파티션 막힘 관리

    private boolean isBlocked(Object key) {
        AtomicInteger count = parkedByPartition.get(key);
        return count != null && count.get() > 0;
    }

    private void park(Object key) {
        parkedByPartition.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();
    }

    private void unpark(Object key) {
        parkedByPartition.computeIfPresent(key, (k, count) -> count.decrementAndGet() <= 0 ? null : count);
    }

    /** 테스트용: 파티션이 막혀 있는지 */
    boolean isPartitionBlocked(Object key) {
        return isBlocked(key);
    }

    // ---------------------------------------------------------------- 오래된 빈 컨슈머 정리

    @Scheduled(initialDelay = 60_000, fixedDelay = 3_600_000)
    public void cleanupDeadConsumers() {
        try {
            StreamInfo.XInfoConsumers consumers = streamRedisTemplate.opsForStream().consumers(streamKey, group);
            consumers.forEach(consumer -> {
                if (consumerName.equals(consumer.consumerName())) {
                    return;
                }
                if (consumer.pendingCount() == 0 && consumer.idleTimeMs() > DEAD_CONSUMER_IDLE_MILLIS) {
                    streamRedisTemplate.opsForStream().deleteConsumer(streamKey, Consumer.from(group, consumer.consumerName()));
                    log.info("Removed idle stream consumer. stream={}, consumer={}", streamKey, consumer.consumerName());
                }
            });
        } catch (Exception e) {
            log.warn("Stream consumer cleanup failed. stream={}", streamKey, e);
        }
    }

    // ----------------------------------------------------------------

    // 레코드 ID 앞부분은 XADD 시각(ms) → 발행부터 처리 시작까지 스트림에서 기다린 시간
    private void recordWaitTime(MapRecord<String, Object, Object> record) {
        long waitMillis = System.currentTimeMillis() - record.getId().getTimestamp();
        Timer.builder("stream.consume.wait")
                .tag("stream", streamKey)
                .publishPercentileHistogram()
                .register(meterRegistry)
                .record(Duration.ofMillis(Math.max(waitMillis, 0)));
    }

    private Timer handleTimer() {
        return Timer.builder("stream.consume.handle")
                .tag("stream", streamKey)
                .publishPercentileHistogram()
                .register(meterRegistry);
    }

    private void acknowledge(MapRecord<String, Object, Object> record) {
        streamRedisTemplate.opsForStream().acknowledge(streamKey, group, record.getId());
    }

    private String retryKey(RecordId id) {
        return retryKeyPrefix + id.getValue();
    }

    private int getRetryCount(MapRecord<String, Object, Object> record) {
        Object val = streamRedisTemplate.opsForValue().get(retryKey(record.getId()));
        return val == null ? 0 : Integer.parseInt(val.toString());
    }

    private void increaseRetryCount(MapRecord<String, Object, Object> record) {
        streamRedisTemplate.opsForValue().increment(retryKey(record.getId()));
    }

    private void clearRetryCount(MapRecord<String, Object, Object> record) {
        streamRedisTemplate.delete(retryKey(record.getId()));
    }

    private void moveToDLQ(MapRecord<String, Object, Object> record) {

        Map<String, Object> dlqData = new HashMap<>();
        dlqData.put("original", record.getValue());
        dlqData.put("failedAt", System.currentTimeMillis());
        dlqData.put("recordId", record.getId().getValue());

        streamRedisTemplate.opsForStream().add(
                StreamRecords.mapBacked(dlqData)
                        .withStreamKey(dlqStreamKey)
        );
    }

    private String processedKey(String recordId) {
        return processedKeyPrefix + recordId;
    }

    private boolean tryStartProcess(String recordId) {
        Boolean success = streamRedisTemplate.opsForValue()
                .setIfAbsent(processedKey(recordId), PROCESSING, Duration.ofMinutes(5));

        return Boolean.TRUE.equals(success);
    }

    private void markProcessed(String recordId) {
        streamRedisTemplate.opsForValue()
                .set(processedKey(recordId), DONE, Duration.ofHours(24));
    }

    private String getStatus(String recordId) {
        Object val = streamRedisTemplate.opsForValue().get(processedKey(recordId));

        return val == null ? null : val.toString();
    }

    private void clearProcessingMark(String recordId) {
        streamRedisTemplate.delete(processedKey(recordId));
    }
}
