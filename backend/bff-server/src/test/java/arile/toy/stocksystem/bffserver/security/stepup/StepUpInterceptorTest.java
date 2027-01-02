package arile.toy.stocksystem.bffserver.security.stepup;

import arile.toy.stocksystem.bffserver.exception.stepup.StepUpRequiredException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class StepUpInterceptorTest {

    private final StepUpService stepUpService = mock(StepUpService.class);

    @SuppressWarnings("unchecked")
    private StepUpInterceptor interceptor(StepUpService service) {
        ObjectProvider<StepUpService> provider = mock(ObjectProvider.class);
        given(provider.getIfAvailable()).willReturn(service);
        return new StepUpInterceptor(provider);
    }

    private static MockHttpServletRequest request(String method, String token) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api/v1/admin/trading-halt");
        if (token != null) {
            request.addHeader("X-Step-Up-Token", token);
        }
        return request;
    }

    private static void login(String username) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(username, null, AuthorityUtils.createAuthorityList("ROLE_ADMIN")));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("쓰기 요청(POST·PUT·PATCH·DELETE)은 로그인한 사용자의 추가 인증 토큰을 확인한다")
    void writeRequiresToken() {
        login("admin");

        for (String method : new String[]{"POST", "PUT", "PATCH", "DELETE"}) {
            assertThat(interceptor(stepUpService).preHandle(request(method, "token-1"), new MockHttpServletResponse(), new Object())).isTrue();
        }
        verify(stepUpService, org.mockito.Mockito.times(4)).require("admin", "token-1");
    }

    @Test
    @DisplayName("토큰이 맞지 않으면 StepUpService 의 428 이 그대로 나간다")
    void invalidToken() {
        login("admin");
        willThrow(new StepUpRequiredException()).given(stepUpService).require("admin", null);

        assertThatThrownBy(() -> interceptor(stepUpService).preHandle(request("PUT", null), new MockHttpServletResponse(), new Object()))
                .isInstanceOf(StepUpRequiredException.class);
    }

    @Test
    @DisplayName("조회(GET)는 묻지 않는다")
    void readIsFree() {
        login("admin");

        assertThat(interceptor(stepUpService).preHandle(request("GET", null), new MockHttpServletResponse(), new Object())).isTrue();
        verify(stepUpService, never()).require(any(), any());
    }

    @Test
    @DisplayName("로그인하지 않은 요청은 보안 필터에 맡긴다 (여기서 막지 않음)")
    void anonymous() {
        assertThat(interceptor(stepUpService).preHandle(request("POST", null), new MockHttpServletResponse(), new Object())).isTrue();
        verify(stepUpService, never()).require(any(), any());
    }

    @Test
    @DisplayName("StepUpService 가 없으면 통과시키지 않고 428 (보호가 빠진 채 열리지 않게)")
    void failClosed() {
        login("admin");

        assertThatThrownBy(() -> interceptor(null).preHandle(request("POST", "token-1"), new MockHttpServletResponse(), new Object()))
                .isInstanceOf(StepUpRequiredException.class);
    }

    @Test
    @DisplayName("보호 경로: 관리자 전체, 본인 계좌 초기화, 2단계 인증 등록 시작")
    void paths() {
        assertThat(StepUpInterceptor.PATHS)
                .containsExactly("/api/v1/admin/**", "/api/v1/account/reset", "/api/v1/auth/totp/setup");
    }
}
