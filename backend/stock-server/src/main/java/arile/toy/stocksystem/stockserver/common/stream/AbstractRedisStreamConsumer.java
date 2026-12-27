package arile.toy.stocksystem.stockserver.common.stream;

import arile.toy.stocksystem.common.stream.RedisStreamConsumerSupport;
import org.springframework.data.redis.core.RedisTemplate;

/**
 * stock-server Redis Stream 요청 컨슈머 기반 클래스.
 * 실제 처리는 common 모듈의 RedisStreamConsumerSupport 가 맡는다 (account-server 와 같은 코드).
 * 하위 컨슈머들이 쓰는 생성자 형태와 Redis 키 이름을 정해 주는 얇은 어댑터.
 * - 처리 상태 키: processed:{namespace}:{streamKey}:{recordId}
 * - 재시도 횟수 키: retry:{namespace}:{streamKey}:{recordId}
 */
public abstract class AbstractRedisStreamConsumer extends RedisStreamConsumerSupport {

    /**
     * @param streamKey    읽을 스트림 키 (예: order-1)
     * @param group        컨슈머 그룹
     * @param eventType    처리할 이벤트 type 값 (예: ORDER_CREATED). 다른 type은 처리 없이 ack
     * @param keyNamespace 처리 상태·재시도 횟수 Redis 키 구분자 (예: order -> processed:order:, retry:order:)
     * @param dlqStreamKey 재시도 한도 초과 시 옮길 스트림 키 (예: order-dlq)
     */
    protected AbstractRedisStreamConsumer(RedisTemplate<String, Object> streamRedisTemplate,
                                          String streamKey, String group, String eventType,
                                          String keyNamespace, String dlqStreamKey) {
        super(streamRedisTemplate, streamKey, group, eventType,
                // 재시작해도 같은 이름이어야 자기 pending 을 이어서 처리하고, 죽은 컨슈머가 그룹에 쌓이지 않는다
                "stock-server-" + System.getenv().getOrDefault("SERVER_GROUP", "A"),
                "processed:" + keyNamespace + ":" + streamKey + ":",
                "retry:" + keyNamespace + ":" + streamKey + ":",
                dlqStreamKey);
    }
}
