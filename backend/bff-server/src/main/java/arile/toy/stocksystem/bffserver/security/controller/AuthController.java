package arile.toy.stocksystem.bffserver.security.controller;

import arile.toy.stocksystem.bffserver.security.cookie.RefreshTokenCookieWriter;
import arile.toy.stocksystem.bffserver.security.repository.RefreshTokenRepository;
import arile.toy.stocksystem.bffserver.security.service.JwtService;
import arile.toy.stocksystem.bffserver.user.service.UserService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final JwtService jwtService;
    private final UserService userService;
    private final RefreshTokenRepository refreshTokenRepository;
    private final RefreshTokenCookieWriter refreshTokenCookieWriter;
    private final Clock clock;
    // 재발급에 쓴 토큰이 이 시간 안에 다시 오면 같은 브라우저의 여러 탭이 동시에 보낸 요청으로 봄
    private final Duration reuseGrace;

    public AuthController(JwtService jwtService,
                          UserService userService,
                          RefreshTokenRepository refreshTokenRepository,
                          RefreshTokenCookieWriter refreshTokenCookieWriter,
                          Clock clock,
                          @Value("${auth.refresh.reuse-grace:3s}") Duration reuseGrace) {
        this.jwtService = jwtService;
        this.userService = userService;
        this.refreshTokenRepository = refreshTokenRepository;
        this.refreshTokenCookieWriter = refreshTokenCookieWriter;
        this.clock = clock;
        this.reuseGrace = reuseGrace;
    }

    @PostMapping("/refresh")
    public ResponseEntity<?> refreshToken(
            @CookieValue(name = "refreshToken", required = false) String refreshToken,
            HttpServletResponse response) {

        if (refreshToken == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        try {
            String username = jwtService.getUsernameFromRefreshToken(refreshToken);
            String jti = jwtService.getJtiFromRefreshToken(refreshToken);

            // 꺼내면서 삭제(원자적) — 같은 토큰으로 동시에 두 번 재발급되지 않게, 주인도 확인
            String owner = refreshTokenRepository.consume(jti);
            if (owner == null) {
                revokeIfReused(username, jti);
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            }
            if (!owner.equals(username)) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            }

            var userDetails = userService.loadUserByUsername(username);

            String newAccessToken = jwtService.generateAccessToken(userDetails);
            String newRefreshToken = jwtService.generateRefreshToken(userDetails);

            String newJti = jwtService.getJtiFromRefreshToken(newRefreshToken);

            refreshTokenRepository.save(
                    newJti,
                    username,
                    jwtService.getRefreshValidity()
            );

            // Secure·SameSite·Path 를 한곳에서
            refreshTokenCookieWriter.write(response, newRefreshToken, jwtService.getRefreshValidity());

            return ResponseEntity.ok(Map.of("accessToken", newAccessToken));

        } catch (Exception e) {
            
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
    }

    /**
     * 이미 재발급에 쓴 토큰이 다시 오면, 토큰이 복사돼 두 곳에서 쓰이고 있다는 뜻이므로 이 사용자의 세션을 모두 끊음
     * (먼저 쓴 쪽이 공격자든 사용자든 나중에 온 쪽에서 드러남, 사용자는 비밀번호로 다시 로그인)
     *  - 서명·만료를 먼저 검사했으므로 토큰의 username 은 믿을 수 있음
     *  - 재발급 직후 reuseGrace 안에 온 것은 여러 탭이 같은 쿠키로 동시에 보낸 요청으로 보고 401 만 줌
     *  - 재발급에 쓴 적이 없는 토큰(로그아웃·폐기로 지운 토큰)은 그냥 401
     */
    private void revokeIfReused(String username, String jti) {
        refreshTokenRepository.rotatedAt(jti).ifPresent(rotatedAt -> {
            Duration elapsed = Duration.between(rotatedAt, Instant.now(clock));
            if (elapsed.compareTo(reuseGrace) < 0) {
                log.info("Refresh token reused within grace period. username={}, elapsedMs={}", username, elapsed.toMillis());
                return;
            }
            log.warn("Refresh token reuse detected. Revoking all sessions. username={}, elapsedMs={}", username, elapsed.toMillis());
            userService.revokeAllSessions(username, "refresh token reuse");
        });
    }
}
