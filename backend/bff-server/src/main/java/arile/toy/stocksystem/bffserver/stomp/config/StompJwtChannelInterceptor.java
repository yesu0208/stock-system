package arile.toy.stocksystem.bffserver.stomp.config;

import arile.toy.stocksystem.bffserver.security.service.JwtService;
import arile.toy.stocksystem.bffserver.security.service.TokenRevocationService;
import arile.toy.stocksystem.bffserver.user.service.UserService;
import io.jsonwebtoken.JwtException;
import lombok.RequiredArgsConstructor;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Component;

@RequiredArgsConstructor
@Component
public class StompJwtChannelInterceptor implements ChannelInterceptor {

    private final JwtService jwtService;
    private final UserService userService;
    private final TokenRevocationService tokenRevocationService;   // 폐기된 토큰으로 재연결 차단

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor =
                MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);

        if (StompCommand.CONNECT.equals(accessor.getCommand())) {
            String authHeader = accessor.getFirstNativeHeader("Authorization");

            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                // 토큰이 없으면 익명 연결로 허용 (지수 등 공개 채널 구독용)
                return message;
            }

            String accessToken = authHeader.substring(7);
            JwtService.AccessTokenClaims claims = jwtService.parseAccessToken(accessToken);
            String username = claims == null ? null : claims.username();

            if (username == null) {
                throw new JwtException("Authorization failed: JWT is expired.");
            }

            // 비밀번호 변경 등으로 폐기된 토큰이면 거절 → 클라이언트가 재발급(실패 시 로그아웃)
            if (tokenRevocationService.isRevoked(username, claims.issuedAt())) {
                throw new JwtException("Authorization failed: JWT is revoked.");
            }

            var userDetails = userService.loadUserByUsername(username);

            var authentication = new UsernamePasswordAuthenticationToken(
                    userDetails, null, userDetails.getAuthorities()
            );

            accessor.setUser(authentication);
        }

        return message;
    }
}
