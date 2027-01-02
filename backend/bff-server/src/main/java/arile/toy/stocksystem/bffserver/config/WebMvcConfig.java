package arile.toy.stocksystem.bffserver.config;

import arile.toy.stocksystem.bffserver.admin.audit.AdminAuditInterceptor;
import arile.toy.stocksystem.bffserver.security.ratelimit.OrderRateLimitInterceptor;
import arile.toy.stocksystem.bffserver.security.stepup.StepUpInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@RequiredArgsConstructor
public class WebMvcConfig implements WebMvcConfigurer {

    private final OrderRateLimitInterceptor orderRateLimitInterceptor;
    private final AdminAuditInterceptor adminAuditInterceptor;
    private final StepUpInterceptor stepUpInterceptor;

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/uploads/**")
                .addResourceLocations("file:uploads/");
    }

    /** 사용자별 주문 속도 제한 (주문·취소·자동주문 등 POST), 관리자 접근 기록, 위험한 작업의 추가 인증 */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(orderRateLimitInterceptor)
                .addPathPatterns(OrderRateLimitInterceptor.PATHS);
        // 관리자 API 접근 기록
        registry.addInterceptor(adminAuditInterceptor)
                .addPathPatterns(AdminAuditInterceptor.PATH);
        // 위험한 작업의 추가 인증 (접근 기록 다음 → 거절된 시도도 기록됨)
        registry.addInterceptor(stepUpInterceptor)
                .addPathPatterns(StepUpInterceptor.PATHS);
    }
}
