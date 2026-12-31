package arile.toy.stocksystem.stockserver.external.stock.handler;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import arile.toy.stocksystem.stockserver.external.stock.event.ApprovalKeyRejectedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.util.Locale;


@Component
@RequiredArgsConstructor
@Slf4j
public class StateTickMessageHandler {

    private final ObjectMapper objectMapper;

    private ApplicationEventPublisher eventPublisher;   // 승인키 거절 알림 (테스트에서는 없음)

    @Autowired(required = false)
    public void setEventPublisher(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    public void handle(String message) {
        try {
            JsonNode root = objectMapper.readTree(message);
            if (root.path("body").has("msg1")) {

                String msg1 = root.path("body").path("msg1").asText();

                // 승인키 거절(예: "invalid approval : NOT FOUND") → 새 승인키로 다시 연결하도록 알림
                if ("1".equals(root.path("body").path("rt_cd").asText())
                        && msg1.toLowerCase(Locale.ROOT).contains("approval")) {
                    log.error("KIS subscribe rejected. msg_cd={}, msg1={}", root.path("body").path("msg_cd").asText(), msg1);
                    if (eventPublisher != null) {
                        eventPublisher.publishEvent(new ApprovalKeyRejectedEvent(msg1));
                    }
                    return;
                }

                switch (msg1) {
                    case "SUBSCRIBE SUCCESS" -> log.info("External stock websocket subscribe success.");
                    case "UNSUBSCRIBE SUCCESS" -> log.info("External stock websocket unsubscribe success.");
                    case "UNSUBSCRIBE ERROR(not found!)" -> log.warn("External stock websocket unsubscribe error. (not found!)");
                    case "ALREADY IN SUBSCRIBE" -> log.warn("External stock websocket already in subscribe.");
                    default -> log.warn("JSON PARSING ERROR : input not found");
                }

            } else if (root.path("header").path("tr_id").asText().equals("PINGPONG")) { // {"header":{"tr_id":"PINGPONG","datetime":"xxxxxxxxxxxxxx"}}
                log.info("PINGPONG");
            }

        } catch (JsonProcessingException exception) {
            log.warn("JSON modification failed in StateTickMessageHandler.", exception);
        }
    }
}
