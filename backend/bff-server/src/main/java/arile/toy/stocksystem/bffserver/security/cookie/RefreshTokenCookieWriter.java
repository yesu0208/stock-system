package arile.toy.stocksystem.bffserver.security.cookie;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 리프레시 토큰 쿠키를 한곳에서 만듦 (로그인·재발급·로그아웃이 같은 속성을 쓰게)
 *  - Secure: 운영 true (application-prod.yaml), 로컬 http 개발은 false
 *  - SameSite=Strict: 다른 사이트에서 시작된 요청에는 쿠키를 보내지 않음 (CSRF 완화)
 *  - Path=/api/v1: 토큰 재발급(/api/v1/auth/refresh)·로그아웃(/api/v1/users/logout)에만 전송
 *    (Path=/ 면 정적 파일·WebSocket·업로드 요청에도 실려 감)
 *  - 이전 버전의 Path=/ 쿠키는 쓸 때마다 함께 지움 (브라우저에 두 개가 남지 않게)
 */
@Component
public class RefreshTokenCookieWriter {

    public static final String NAME = "refreshToken";
    static final String PATH = "/api/v1";
    static final String LEGACY_PATH = "/";

    private final boolean secure;
    private final String sameSite;

    public RefreshTokenCookieWriter(@Value("${auth.cookie.secure:false}") boolean secure,
                                    @Value("${auth.cookie.same-site:Strict}") String sameSite) {
        this.secure = secure;
        this.sameSite = sameSite;
    }

    public void write(HttpServletResponse response, String refreshToken, long maxAgeMillis) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(refreshToken, PATH, Duration.ofMillis(maxAgeMillis)));
        clearLegacy(response);
    }

    public void clear(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie("", PATH, Duration.ZERO));
        clearLegacy(response);
    }

    private void clearLegacy(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie("", LEGACY_PATH, Duration.ZERO));
    }

    private String cookie(String value, String path, Duration maxAge) {
        return ResponseCookie.from(NAME, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite(sameSite)
                .path(path)
                .maxAge(maxAge)
                .build()
                .toString();
    }
}
