package arile.toy.stocksystem.bffserver.admin.audit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 관리자 API 접근 기록: 누가·언제·어디서(IP)·무엇을(메서드·경로)·결과(상태 코드·소요 시간)
 * 전용 로거 이름(ADMIN_AUDIT)으로 남겨 로그 수집기에서 따로 걸러 볼 수 있게 함
 * 실제 IP 는 nginx 가 넘긴 X-Forwarded-For 기준 (server.request.header.forwarded.strategy: web-server)
 */
@Slf4j(topic = "ADMIN_AUDIT")
@Component
public class AdminAuditInterceptor implements HandlerInterceptor {

    public static final String PATH = "/api/v1/admin/**";
    static final String START_ATTRIBUTE = AdminAuditInterceptor.class.getName() + ".start";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        request.setAttribute(START_ATTRIBUTE, System.nanoTime());
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        log.info(describe(request, response, ex));
    }

    /** 기록 한 줄 (테스트에서 내용 확인용으로 분리) */
    static String describe(HttpServletRequest request, HttpServletResponse response, Exception ex) {
        Object start = request.getAttribute(START_ATTRIBUTE);
        long elapsedMs = start instanceof Long nanos ? (System.nanoTime() - nanos) / 1_000_000 : -1;
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        String admin = authentication == null ? "anonymous" : authentication.getName();
        String query = request.getQueryString();

        return "admin=" + admin
                + " ip=" + request.getRemoteAddr()
                + " method=" + request.getMethod()
                + " uri=" + request.getRequestURI() + (query == null ? "" : "?" + query)
                + " status=" + response.getStatus()
                + " elapsedMs=" + elapsedMs
                + (ex == null ? "" : " error=" + ex.getClass().getSimpleName());
    }
}
