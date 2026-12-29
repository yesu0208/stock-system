package arile.toy.stocksystem.bffserver.security.ratelimit;

import arile.toy.stocksystem.bffserver.exception.RateLimitExceededException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;

/**
 * 사용자별 주문 속도 제한 (토큰 버킷)
 * 주문·취소·자동주문·트레일링·OTOCO·알림 등록(POST)에만 적용 — 조회는 제한하지 않음
 * 기본: 최대 20건 연속, 초당 5건씩 회복 (사람이 누르는 속도로는 걸리지 않고, 스크립트 폭주만 막음)
 */
@Component
public class OrderRateLimitInterceptor implements HandlerInterceptor {

    /** WebMvcConfig 에 등록할 경로 */
    public static final List<String> PATHS = List.of(
            "/api/v1/orders", "/api/v1/cancels",
            "/api/v1/auto-orders", "/api/v1/auto-orders/cancel",
            "/api/v1/trailing-stops", "/api/v1/trailing-stops/cancel",
            "/api/v1/otocos", "/api/v1/otocos/cancel",
            "/api/v1/alerts", "/api/v1/alerts/cancel");

    static final String KEY_PREFIX = "rate:order:";

    /** 컨트롤러 슬라이스 테스트(@WebMvcTest)처럼 Redis 가 없는 환경에서는 없음 → 제한하지 않음 */
    private final ObjectProvider<RedisTokenBucket> tokenBucket;
    private final boolean enabled;
    private final int capacity;
    private final double refillPerSecond;

    public OrderRateLimitInterceptor(ObjectProvider<RedisTokenBucket> tokenBucket,
                                     @Value("${rate-limit.order.enabled:true}") boolean enabled,
                                     @Value("${rate-limit.order.capacity:20}") int capacity,
                                     @Value("${rate-limit.order.refill-per-second:5}") double refillPerSecond) {
        this.tokenBucket = tokenBucket;
        this.enabled = enabled;
        this.capacity = capacity;
        this.refillPerSecond = refillPerSecond;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!enabled || !"POST".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication instanceof AnonymousAuthenticationToken
                || !authentication.isAuthenticated()) {
            return true;   // 인증은 보안 필터가 거절
        }
        RedisTokenBucket bucket = tokenBucket.getIfAvailable();
        if (bucket != null && !bucket.tryConsume(KEY_PREFIX + authentication.getName(), capacity, refillPerSecond)) {
            response.setHeader(HttpHeaders.RETRY_AFTER, "1");
            throw new RateLimitExceededException();
        }
        return true;
    }
}
