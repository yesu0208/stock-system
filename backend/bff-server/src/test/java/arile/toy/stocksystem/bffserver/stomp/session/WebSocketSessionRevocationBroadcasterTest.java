package arile.toy.stocksystem.bffserver.stomp.session;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@DisplayName("[Stomp] WebSocket 세션 폐기 알림(Redis Pub/Sub) 테스트")
class WebSocketSessionRevocationBroadcasterTest {

    private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
    private final RedisMessageListenerContainer container = mock(RedisMessageListenerContainer.class);
    private final WebSocketSessionRegistry sessionRegistry = mock(WebSocketSessionRegistry.class);
    private final WebSocketSessionRevocationBroadcaster sut =
            new WebSocketSessionRevocationBroadcaster(redisTemplate, container, sessionRegistry);

    private static DefaultMessage message(String body) {
        return new DefaultMessage(WebSocketSessionRevocationBroadcaster.CHANNEL.getBytes(StandardCharsets.UTF_8),
                body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("시작할 때 폐기 알림 채널을 구독한다")
    void subscribe() {
        sut.subscribe();

        verify(container).addMessageListener(sut, new ChannelTopic(WebSocketSessionRevocationBroadcaster.CHANNEL));
    }

    @Test
    @DisplayName("broadcast: 사용자명을 채널로 보내고, 직접 끊지는 않는다 (자기 인스턴스도 메시지를 받아 끊음)")
    void broadcast() {
        sut.broadcast("alice");

        verify(redisTemplate).convertAndSend(WebSocketSessionRevocationBroadcaster.CHANNEL, "alice");
        verify(sessionRegistry, never()).closeSessions(anyString());
    }

    @Test
    @DisplayName("broadcast: Redis 로 보내지 못하면 이 인스턴스의 연결이라도 끊는다")
    void broadcast_redisDown() {
        willThrow(new RedisConnectionFailureException("down"))
                .given(redisTemplate).convertAndSend(WebSocketSessionRevocationBroadcaster.CHANNEL, "alice");

        sut.broadcast("alice");

        verify(sessionRegistry).closeSessions("alice");
    }

    @Test
    @DisplayName("onMessage: 받은 사용자의 세션을 이 인스턴스에서 끊는다")
    void onMessage() {
        sut.onMessage(message("alice"), null);

        verify(sessionRegistry).closeSessions("alice");
    }

    @Test
    @DisplayName("onMessage: 빈 메시지는 무시한다")
    void onMessage_blank() {
        sut.onMessage(message(" "), null);

        verify(sessionRegistry, never()).closeSessions(anyString());
    }
}
