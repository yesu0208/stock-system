package arile.toy.stocksystem.bffserver.stomp.session;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 열린 WebSocket 세션 목록 — 비밀번호 변경 등으로 토큰을 폐기할 때 그 사용자의 연결을 끊기 위함
 * STOMP 세션 ID(simpSessionId)는 WebSocket 세션 ID 와 같으므로, CONNECT 이벤트에서 사용자와 묶음
 * 끊긴 클라이언트는 재연결 때 CONNECT 에서 폐기 여부를 다시 확인받음(StompJwtChannelInterceptor)
 */
@Slf4j
@Component
public class WebSocketSessionRegistry {

    /** 서버가 토큰 폐기로 끊었음을 알리는 종료 코드 (4000~4999 는 애플리케이션 정의) */
    public static final CloseStatus TOKEN_REVOKED = new CloseStatus(4001, "TOKEN_REVOKED");

    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, String> sessionUsers = new ConcurrentHashMap<>();

    /** StompConfig 의 WebSocket 전송 설정에 등록 */
    public WebSocketHandler decorate(WebSocketHandler handler) {
        return new WebSocketHandlerDecorator(handler) {
            @Override
            public void afterConnectionEstablished(WebSocketSession session) throws Exception {
                sessions.put(session.getId(), session);
                super.afterConnectionEstablished(session);
            }

            @Override
            public void afterConnectionClosed(WebSocketSession session, CloseStatus closeStatus) throws Exception {
                sessions.remove(session.getId());
                sessionUsers.remove(session.getId());
                super.afterConnectionClosed(session, closeStatus);
            }
        };
    }

    /** STOMP CONNECT(인증된 연결) 때 사용자와 묶음 */
    public void bindUser(String sessionId, String username) {
        if (sessionId != null && username != null) {
            sessionUsers.put(sessionId, username);
        }
    }

    /** 이 사용자의 열린 연결을 모두 끊음. 끊은 개수 */
    public int closeSessions(String username) {
        List<String> sessionIds = sessionUsers.entrySet().stream()
                .filter(e -> e.getValue().equals(username))
                .map(Map.Entry::getKey)
                .toList();
        int closed = 0;
        for (String sessionId : sessionIds) {
            WebSocketSession session = sessions.get(sessionId);
            sessionUsers.remove(sessionId);
            if (session == null || !session.isOpen()) {
                continue;
            }
            try {
                session.close(TOKEN_REVOKED);
                closed++;
            } catch (IOException | RuntimeException e) {
                log.warn("Failed to close WebSocket session. username={}, sessionId={}", username, sessionId, e);
            }
        }
        if (closed > 0) {
            log.info("Closed WebSocket sessions after token revocation. username={}, count={}", username, closed);
        }
        return closed;
    }
}
