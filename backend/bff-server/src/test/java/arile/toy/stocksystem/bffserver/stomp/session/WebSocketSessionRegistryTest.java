package arile.toy.stocksystem.bffserver.stomp.session;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@DisplayName("[Stomp] 열린 WebSocket 세션 기록 테스트")
class WebSocketSessionRegistryTest {

    private final WebSocketSessionRegistry sut = new WebSocketSessionRegistry();
    private final WebSocketHandler decorated = sut.decorate(mock(WebSocketHandler.class));

    private WebSocketSession open(String id) throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        given(session.getId()).willReturn(id);
        given(session.isOpen()).willReturn(true);
        decorated.afterConnectionEstablished(session);
        return session;
    }

    @Test
    @DisplayName("해당 사용자의 열린 세션만 '토큰 폐기' 코드로 끊는다")
    void closesOnlyThatUser() throws Exception {
        WebSocketSession a1 = open("s1");
        WebSocketSession a2 = open("s2");
        WebSocketSession b1 = open("s3");
        sut.bindUser("s1", "alice");
        sut.bindUser("s2", "alice");
        sut.bindUser("s3", "bob");

        assertThat(sut.closeSessions("alice")).isEqualTo(2);

        verify(a1).close(WebSocketSessionRegistry.TOKEN_REVOKED);
        verify(a2).close(WebSocketSessionRegistry.TOKEN_REVOKED);
        verify(b1, never()).close(any(CloseStatus.class));
        assertThat(sut.closeSessions("alice")).isZero();   // 이미 끊은 세션은 기록에서 빠짐
    }

    @Test
    @DisplayName("닫힌 세션은 기록에서 지워 끊지 않는다")
    void closedSessionsAreForgotten() throws Exception {
        WebSocketSession session = open("s1");
        sut.bindUser("s1", "alice");
        decorated.afterConnectionClosed(session, CloseStatus.NORMAL);

        assertThat(sut.closeSessions("alice")).isZero();
        verify(session, never()).close(any(CloseStatus.class));
    }
}
