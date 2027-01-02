package arile.toy.stocksystem.bffserver.security.controller;

import arile.toy.stocksystem.bffserver.exception.user.UserNotFoundException;
import arile.toy.stocksystem.bffserver.security.config.JwtAuthenticationEntryPoint;
import arile.toy.stocksystem.bffserver.security.config.SecurityConfig;
import arile.toy.stocksystem.bffserver.security.cookie.RefreshTokenCookieWriter;
import arile.toy.stocksystem.bffserver.security.repository.RefreshTokenRepository;
import arile.toy.stocksystem.bffserver.security.service.JwtService;
import arile.toy.stocksystem.bffserver.security.service.TokenRevocationService;
import arile.toy.stocksystem.bffserver.user.notifier.SlackNotifier;
import arile.toy.stocksystem.bffserver.user.service.UserService;
import io.jsonwebtoken.ExpiredJwtException;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AuthController.class)
@Import({SecurityConfig.class, JwtAuthenticationEntryPoint.class, RefreshTokenCookieWriter.class,   // 실제 쿠키 생성기
        AuthControllerTest.FixedClockConfig.class})
@ActiveProfiles("test")
class AuthControllerTest {

    private static final String URL = "/api/v1/auth/refresh";
    private static final long REFRESH_VALIDITY = 7L * 24 * 60 * 60 * 1000;
    private static final Instant NOW = Instant.parse("2027-01-02T06:00:00Z");

    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean private JwtService jwtService;
    @MockitoBean private TokenRevocationService tokenRevocationService;   // JwtAuthenticationFilter 의존성
    @MockitoBean private UserService userService;
    @MockitoBean private RefreshTokenRepository refreshTokenRepository;
    @MockitoBean private SlackNotifier slackNotifier;

    private final UserDetails user = User.withUsername("user1").password("pw").roles("USER").build();

    private void givenValidOldToken() {
        given(jwtService.getUsernameFromRefreshToken("old-refresh")).willReturn("user1");
        given(jwtService.getJtiFromRefreshToken("old-refresh")).willReturn("jti-old");
    }

    @Test
    @DisplayName("리프레시 토큰을 폐기하고 새 액세스·리프레시 토큰을 발급해, 리프레시 토큰은 HttpOnly 쿠키로 내려준다")
    void refresh_rotatesTokens() throws Exception {
        givenValidOldToken();
        given(refreshTokenRepository.consume("jti-old")).willReturn("user1");   // 꺼내면서 삭제
        given(userService.loadUserByUsername("user1")).willReturn(user);
        given(jwtService.generateAccessToken(user)).willReturn("new-access");
        given(jwtService.generateRefreshToken(user)).willReturn("new-refresh");
        given(jwtService.getJtiFromRefreshToken("new-refresh")).willReturn("jti-new");
        given(jwtService.getRefreshValidity()).willReturn(REFRESH_VALIDITY);

        mockMvc.perform(post(URL).cookie(new Cookie("refreshToken", "old-refresh")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("new-access"))
                .andExpect(cookie().value("refreshToken", "new-refresh"))
                .andExpect(cookie().httpOnly("refreshToken", true))
                .andExpect(cookie().path("refreshToken", "/api/v1"))   // 재발급·로그아웃 경로에만
                .andExpect(cookie().maxAge("refreshToken", 7 * 24 * 60 * 60))
                .andExpect(header().stringValues(HttpHeaders.SET_COOKIE, hasItem(allOf(
                        containsString("refreshToken=new-refresh"), containsString("SameSite=Strict")))))
                // 이전 버전의 Path=/ 쿠키는 지움
                .andExpect(header().stringValues(HttpHeaders.SET_COOKIE, hasItem(allOf(
                        containsString("refreshToken=;"), containsString("Path=/;"), containsString("Max-Age=0")))));

        // 기존 토큰을 먼저 꺼내 폐기한 뒤 새 토큰을 저장한다 (재사용 방지)
        InOrder inOrder = inOrder(refreshTokenRepository);
        inOrder.verify(refreshTokenRepository).consume("jti-old");
        inOrder.verify(refreshTokenRepository).save("jti-new", "user1", REFRESH_VALIDITY);
    }

    @Test
    @DisplayName("리프레시 토큰 쿠키가 없으면 401을 반환한다")
    void refresh_withoutCookie_401() throws Exception {
        mockMvc.perform(post(URL))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(jwtService, refreshTokenRepository);
    }

    @Test
    @DisplayName("재발급에 쓴 적 없이 지워진(로그아웃·폐기) 리프레시 토큰이면 401을 반환하고 세션은 끊지 않는다")
    void refresh_revokedToken_401() throws Exception {
        givenValidOldToken();
        given(refreshTokenRepository.consume("jti-old")).willReturn(null);

        mockMvc.perform(post(URL).cookie(new Cookie("refreshToken", "old-refresh")))
                .andExpect(status().isUnauthorized());

        verify(refreshTokenRepository, never()).save(anyString(), anyString(), anyLong());
        verifyNoInteractions(userService);
    }

    @Test
    @DisplayName("재발급에 쓴 토큰이 유예 시간(3초)이 지나 다시 오면 탈취로 보고 그 사용자의 세션을 모두 끊는다")
    void refresh_reusedToken_revokesAllSessions() throws Exception {
        givenValidOldToken();
        given(refreshTokenRepository.consume("jti-old")).willReturn(null);
        given(refreshTokenRepository.rotatedAt("jti-old")).willReturn(Optional.of(NOW.minusSeconds(20 * 60)));

        mockMvc.perform(post(URL).cookie(new Cookie("refreshToken", "old-refresh")))
                .andExpect(status().isUnauthorized());

        verify(userService).revokeAllSessions(eq("user1"), anyString());
        verify(refreshTokenRepository, never()).save(anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("재발급에 쓴 토큰이 유예 시간(3초) 안에 다시 오면 여러 탭의 동시 요청으로 보고 401만 반환한다")
    void refresh_reusedWithinGrace_doesNotRevoke() throws Exception {
        givenValidOldToken();
        given(refreshTokenRepository.consume("jti-old")).willReturn(null);
        given(refreshTokenRepository.rotatedAt("jti-old")).willReturn(Optional.of(NOW.minusMillis(500)));

        mockMvc.perform(post(URL).cookie(new Cookie("refreshToken", "old-refresh")))
                .andExpect(status().isUnauthorized());

        verify(userService, never()).revokeAllSessions(anyString(), anyString());
        verify(refreshTokenRepository, never()).save(anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("유예 시간이 딱 지난 재사용도 탈취로 본다 (경계값)")
    void refresh_reusedAtGraceBoundary_revokes() throws Exception {
        givenValidOldToken();
        given(refreshTokenRepository.consume("jti-old")).willReturn(null);
        given(refreshTokenRepository.rotatedAt("jti-old")).willReturn(Optional.of(NOW.minusSeconds(3)));

        mockMvc.perform(post(URL).cookie(new Cookie("refreshToken", "old-refresh")))
                .andExpect(status().isUnauthorized());

        verify(userService).revokeAllSessions(eq("user1"), anyString());
    }

    @Test
    @DisplayName("저장된 주인과 토큰의 사용자가 다르면 401을 반환한다")
    void refresh_ownerMismatch_401() throws Exception {
        givenValidOldToken();
        given(refreshTokenRepository.consume("jti-old")).willReturn("someone-else");

        mockMvc.perform(post(URL).cookie(new Cookie("refreshToken", "old-refresh")))
                .andExpect(status().isUnauthorized());

        verify(refreshTokenRepository, never()).save(anyString(), anyString(), anyLong());
        verifyNoInteractions(userService);
    }

    @Test
    @DisplayName("만료·위조된 리프레시 토큰이면 401을 반환한다")
    void refresh_invalidToken_401() throws Exception {
        given(jwtService.getUsernameFromRefreshToken("expired-refresh"))
                .willThrow(new ExpiredJwtException(null, mock(io.jsonwebtoken.Claims.class), "expired"));

        mockMvc.perform(post(URL).cookie(new Cookie("refreshToken", "expired-refresh")))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(refreshTokenRepository);
    }

    @Test
    @DisplayName("탈퇴한 사용자면 401을 반환한다 (기존 토큰은 이미 폐기됨)")
    void refresh_userNotFound_401() throws Exception {
        givenValidOldToken();
        given(refreshTokenRepository.consume("jti-old")).willReturn("user1");
        given(userService.loadUserByUsername("user1"))
                .willThrow(new UserNotFoundException());

        mockMvc.perform(post(URL).cookie(new Cookie("refreshToken", "old-refresh")))
                .andExpect(status().isUnauthorized());

        verify(refreshTokenRepository).consume("jti-old");
        verify(refreshTokenRepository, never()).save(anyString(), anyString(), anyLong());
    }
}
