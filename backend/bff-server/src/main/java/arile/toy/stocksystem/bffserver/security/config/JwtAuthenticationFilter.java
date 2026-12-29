package arile.toy.stocksystem.bffserver.security.config;

import arile.toy.stocksystem.bffserver.exception.user.UserNotFoundException;
import arile.toy.stocksystem.bffserver.security.service.JwtService;
import arile.toy.stocksystem.bffserver.user.service.UserService;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.User;
import arile.toy.stocksystem.bffserver.security.service.TokenRevocationService;

@Component
@RequiredArgsConstructor
@Slf4j
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtService jwtService;
    private final UserService userService;
    private final TokenRevocationService tokenRevocationService;

    private static final String BEARER_PREFIX = "Bearer ";

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();

        return path.equals("/api/v1/users/authenticate")
                || path.equals("/api/v1/users")
                || path.equals("/api/v1/users/check-username")
                || path.equals("/api/v1/users/check-nickname")
                || path.equals("/api/v1/auth/refresh")
                || path.equals("/actuator/health")
                || path.equals("/actuator/prometheus")
                || path.startsWith("/uploads/");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {

        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);

        if (authorization == null || !authorization.startsWith(BEARER_PREFIX)) {
            filterChain.doFilter(request, response);
            return;
        }

        String accessToken = authorization.substring(BEARER_PREFIX.length());

        try {
            JwtService.AccessTokenClaims claims = jwtService.parseAccessToken(accessToken);
            String username = claims == null ? null : claims.username();

            if (username != null &&
                    SecurityContextHolder.getContext().getAuthentication() == null) {

                // 비밀번호 변경·강제 로그아웃 이전에 발급된 토큰은 인증하지 않음
                if (tokenRevocationService.isRevoked(username, claims.issuedAt())) {
                    log.debug("Revoked access token. username={}", username);
                    filterChain.doFilter(request, response);
                    return;
                }

                // 토큰의 role 클레임으로 인증 정보를 만듦 (요청마다 DB 에서 사용자를 조회하지 않음)
                // role 클레임이 없는 예전 토큰(발급 후 최대 15분 유효)만 DB 로 확인
                UserDetails userDetails = claims.role() != null
                        ? User.withUsername(username).password("").authorities(claims.role()).build()
                        : userService.loadUserByUsername(username);
                var authentication =
                        new UsernamePasswordAuthenticationToken(
                                userDetails,
                                null,
                                userDetails.getAuthorities());

                authentication.setDetails(
                        new WebAuthenticationDetailsSource().buildDetails(request));

                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
        } catch (JwtException | IllegalArgumentException | UserNotFoundException e) {
            // 위조·손상된 토큰, 빈 토큰, 탈퇴한 사용자의 토큰은 인증 없이 넘김
            // 보호된 API는 이후 JwtAuthenticationEntryPoint가 401을 반환하여 프론트의 재발급·로그아웃 흐름이 동작하고,
            // 공개 API는 익명 요청으로 정상 처리됨.(필터 예외는 GlobalExceptionHandler를 거치지 않아 500이 됨)
            log.debug("JWT authentication skipped. path={}, reason={}", request.getRequestURI(), e.getMessage());
            SecurityContextHolder.clearContext();
        }

        filterChain.doFilter(request, response);
    }
}
