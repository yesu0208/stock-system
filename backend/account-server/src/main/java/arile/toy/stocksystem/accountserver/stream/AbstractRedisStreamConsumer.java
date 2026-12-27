package arile.toy.stocksystem.accountserver.stream;

import arile.toy.stocksystem.common.stream.RedisStreamConsumerSupport;
import org.springframework.data.redis.core.RedisTemplate;

/**
 * account-server Redis Stream 컨슈머 기반 클래스.
 * 실제 처리는 common 모듈의 RedisStreamConsumerSupport 가 맡는다 (stock-server 와 같은 코드).
 * - 처리 상태 키: 하위 클래스가 넘긴 접두사 + recordId
 * - 재시도 횟수 키: retry:{streamKey}:{recordId} (스트림 이름을 넣어, 다른 스트림의 같은 레코드 ID 와 섞이지 않게)
 */
public abstract class AbstractRedisStreamConsumer extends RedisStreamConsumerSupport {

    protected AbstractRedisStreamConsumer(
            RedisTemplate<String, Object> streamRedisTemplate,
            String streamKey,
            String group,
            String eventType,
            String processedKeyPrefix,
            String dlqStreamKey
    ) {
        super(streamRedisTemplate, streamKey, group, eventType,
                // 재시작해도 같은 이름이어야 자기 pending 을 이어서 처리할 수 있다
                "account-server",
                processedKeyPrefix,
                "retry:" + streamKey + ":",
                dlqStreamKey);
    }
}
