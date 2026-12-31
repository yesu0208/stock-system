package arile.toy.stocksystem.bffserver.stomp.session;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * 토큰 폐기 시 모든 bff 인스턴스에서 그 사용자의 WebSocket 연결을 끊음
 * 세션 목록(WebSocketSessionRegistry)은 인스턴스마다 따로 있으므로, Redis Pub/Sub 으로 사용자명을 알리고
 * 각 인스턴스(요청을 받은 인스턴스 포함)가 받아서 자기 세션을 끊음
 * 메시지를 놓친 인스턴스가 있어도 재연결은 CONNECT 에서 폐기 여부를 다시 확인받음(StompJwtChannelInterceptor)
 * 구독 등록은 RedisSubscriberConfig 가 함. 여기서 리스너 컨테이너를 주입받으면
 * UserService → 이 클래스 → 컨테이너 → 구독자 → STOMP 설정 → StompJwtChannelInterceptor → UserService 로 순환이 생겨 기동이 실패함
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WebSocketSessionRevocationBroadcaster implements MessageListener {

    public static final String CHANNEL = "auth:session-revoke";

    private final StringRedisTemplate redisTemplate;
    private final WebSocketSessionRegistry sessionRegistry;

    /** 모든 인스턴스에 알림. Redis 에 보내지 못하면 이 인스턴스의 연결이라도 끊음 */
    public void broadcast(String username) {
        try {
            redisTemplate.convertAndSend(CHANNEL, username);
        } catch (RuntimeException e) {
            log.warn("WebSocket 세션 폐기 알림 publish 실패, 이 인스턴스만 끊음. username={}", username, e);
            sessionRegistry.closeSessions(username);
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String username = new String(message.getBody(), StandardCharsets.UTF_8);
        if (!username.isBlank()) {
            sessionRegistry.closeSessions(username);
        }
    }
}
