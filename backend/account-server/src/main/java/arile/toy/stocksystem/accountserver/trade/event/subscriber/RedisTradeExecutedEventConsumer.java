package arile.toy.stocksystem.accountserver.trade.event.subscriber;

import arile.toy.stocksystem.accountserver.stream.AbstractRedisStreamConsumer;
import arile.toy.stocksystem.accountserver.trade.event.TradeExecutedEvent;
import arile.toy.stocksystem.accountserver.trade.service.TradeExecutionApplyService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class RedisTradeExecutedEventConsumer extends AbstractRedisStreamConsumer {

    private final TradeExecutionApplyService tradeExecutionApplyService;
    private final ObjectMapper objectMapper;
    private final int workers;

    public RedisTradeExecutedEventConsumer(
            RedisTemplate<String, Object> streamRedisTemplate,
            TradeExecutionApplyService tradeExecutionApplyService,
            ObjectMapper objectMapper,
            @Value("${redis.streams.trade-executed.key}") String streamKey,
            @Value("${redis.streams.trade-executed.consumer-group}") String group,
            @Value("${redis.streams.trade-executed.workers:1}") int workers
    ) {
        // 이벤트 타입·처리 키 접두사·DLQ 를 생성자로 넘김 (공통 기반 클래스 방식)
        super(streamRedisTemplate, streamKey, group, "TRADE_EXECUTED", "processed:tradeExecuted:", "trade-executed-dlq");
        this.tradeExecutionApplyService = tradeExecutionApplyService;
        this.objectMapper = objectMapper;
        this.workers = workers;
    }

    @Override
    protected Object partitionKey(MapRecord<String, Object, Object> record) {
        try {
            return objectMapper.readTree((String) record.getValue().get("payload")).path("username").asText(null);
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    protected int workerCount() {
        return workers;
    }




    @Override
    protected void handle(MapRecord<String, Object, Object> record) {
        String payload = (String) record.getValue().get("payload");

        try {
            TradeExecutedEvent event = objectMapper.readValue(payload, TradeExecutedEvent.class);
            tradeExecutionApplyService.apply(event);
        } catch (Exception e) {
            log.error("Failed to parse/apply TradeExecutedEvent. payload={}", payload, e);
            throw new IllegalStateException(e);
        }
    }
}
