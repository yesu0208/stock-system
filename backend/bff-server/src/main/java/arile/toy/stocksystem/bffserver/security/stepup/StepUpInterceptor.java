package arile.toy.stocksystem.bffserver.security.stepup;

import arile.toy.stocksystem.bffserver.exception.stepup.StepUpRequiredException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;
import java.util.Set;

/**
 * 위험한 작업에 추가 인증 토큰(X-Step-Up-Token)을 요구함, 없거나 만료·남의 토큰이면 428
 *  - 관리자 쓰기 작업 전부 (/api/v1/admin/** 의 POST·PUT·PATCH·DELETE): 거래 중단, 기업 행위, 휴장일, 공지, 계좌 초기화 등
 *  - 본인 계좌 초기화 (POST /api/v1/account/reset)
 *  - 2단계 인증 등록 시작 (POST /api/v1/auth/totp/setup): 토큰만 훔친 사람이 자기 OTP 앱으로 남의 계정에 2단계 인증을 켜 계정을 빼앗지 못하게
 * 관리자 접근 기록(AdminAuditInterceptor) 다음에 등록해 거절된 시도도 기록됨
 * StepUpService 가 없으면(컨트롤러 슬라이스 테스트 등) 통과시키지 않고 428 (보호가 빠진 채 열리지 않게)
 */
@Component
public class StepUpInterceptor implements HandlerInterceptor {

    /** WebMvcConfig 에 등록할 경로 (메서드는 preHandle 에서 거름) */
    public static final List<String> PATHS = List.of(
            "/api/v1/admin/**",
            "/api/v1/account/reset",
            "/api/v1/auth/totp/setup");

    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final ObjectProvider<StepUpService> stepUpService;

    public StepUpInterceptor(ObjectProvider<StepUpService> stepUpService) {
        this.stepUpService = stepUpService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!WRITE_METHODS.contains(request.getMethod().toUpperCase())) {
            return true;   // 조회는 묻지 않음
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication instanceof AnonymousAuthenticationToken
                || !authentication.isAuthenticated()) {
            return true;   // 인증·권한은 보안 필터가 거절
        }
        StepUpService service = stepUpService.getIfAvailable();
        if (service == null) {
            throw new StepUpRequiredException();
        }
        service.require(authentication.getName(), request.getHeader(StepUpService.HEADER));
        return true;
    }
}
