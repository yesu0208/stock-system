package arile.toy.stocksystem.bffserver.stomp.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@EnableWebSocketMessageBroker
@Configuration
public class StompConfig implements WebSocketMessageBrokerConfigurer {

    /**
     * WebSocket 접속 허용 Origin: 기본은 프론트 주소(frontend.url, CORS 와 같음)
     * ("*" 로 두면 다른 사이트의 페이지가 사용자 브라우저로 연결해 공개 채널을 읽을 수 있음)
     * 여러 개면 websocket.allowed-origin-patterns 에 쉼표로 (예: https://stock-system.cloud,https://www.stock-system.cloud)
     */
    private final String[] allowedOriginPatterns;

    public StompConfig(@Value("${websocket.allowed-origin-patterns:${frontend.url}}") String[] allowedOriginPatterns) {
        this.allowedOriginPatterns = allowedOriginPatterns;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws-stock")
                .setAllowedOriginPatterns(allowedOriginPatterns)
                .withSockJS();
        registry.addEndpoint("/ws-order")
                .setAllowedOriginPatterns(allowedOriginPatterns)
                .withSockJS();
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/sub");
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
    }
}
