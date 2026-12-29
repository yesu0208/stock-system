package arile.toy.stocksystem.bffserver.admin.audit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("[Admin] 관리자 API 접근 기록 테스트")
class AdminAuditInterceptorTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("관리자·IP·메서드·경로·상태·소요 시간·예외를 한 줄로 남긴다")
    void describe() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "admin", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/api/v1/admin/notices/3");
        request.setRemoteAddr("203.0.113.7");
        request.setQueryString("force=true");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(204);
        AdminAuditInterceptor sut = new AdminAuditInterceptor();

        sut.preHandle(request, response, new Object());
        String line = AdminAuditInterceptor.describe(request, response, new IllegalStateException("x"));

        assertThat(line).contains("admin=admin", "ip=203.0.113.7", "method=DELETE",
                "uri=/api/v1/admin/notices/3?force=true", "status=204", "error=IllegalStateException");
        assertThat(line).doesNotContain("elapsedMs=-1");
    }
}
