package arile.toy.stocksystem.bffserver.security.ratelimit;

import arile.toy.stocksystem.bffserver.exception.RateLimitExceededException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@DisplayName("[Security] 주문 속도 제한 테스트")
class OrderRateLimitInterceptorTest {

    private final RedisTokenBucket bucket = mock(RedisTokenBucket.class);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static ObjectProvider<RedisTokenBucket> provider(RedisTokenBucket bucket) {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        if (bucket != null) {
            factory.registerSingleton("bucket", bucket);
        }
        return factory.getBeanProvider(RedisTokenBucket.class);
    }

    private static void login(String username) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                username, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private static MockHttpServletRequest request(String method) {
        return new MockHttpServletRequest(method, "/api/v1/orders");
    }

    @Test
    @DisplayName("토큰이 남아 있으면 통과, 없으면 429 + Retry-After")
    void limitsPerUser() {
        var sut = new OrderRateLimitInterceptor(provider(bucket), true, 20, 5);
        login("u1");
        given(bucket.tryConsume("rate:order:u1", 20, 5)).willReturn(true, false);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(sut.preHandle(request("POST"), response, new Object())).isTrue();
        assertThatThrownBy(() -> sut.preHandle(request("POST"), response, new Object()))
                .isInstanceOf(RateLimitExceededException.class);
        assertThat(response.getHeader("Retry-After")).isEqualTo("1");
    }

    @Test
    @DisplayName("조회(GET)·비로그인·꺼짐·버킷 없음(슬라이스 테스트)이면 제한하지 않는다")
    void skips() {
        var sut = new OrderRateLimitInterceptor(provider(bucket), true, 20, 5);
        assertThat(sut.preHandle(request("POST"), new MockHttpServletResponse(), new Object())).isTrue();   // 비로그인
        login("u1");
        assertThat(sut.preHandle(request("GET"), new MockHttpServletResponse(), new Object())).isTrue();
        assertThat(new OrderRateLimitInterceptor(provider(bucket), false, 20, 5)
                .preHandle(request("POST"), new MockHttpServletResponse(), new Object())).isTrue();
        assertThat(new OrderRateLimitInterceptor(provider(null), true, 20, 5)
                .preHandle(request("POST"), new MockHttpServletResponse(), new Object())).isTrue();
        verify(bucket, never()).tryConsume(anyString(), anyInt(), anyDouble());
    }

    @Test
    @DisplayName("Redis 오류면 허용한다 (속도 제한 장애로 주문이 막히지 않게)")
    void redisFailure_allows() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        given(template.execute(any(RedisScript.class), anyList(), any(), any(), any()))
                .willThrow(new QueryTimeoutException("timeout"));

        assertThat(new RedisTokenBucket(template).tryConsume("k", 20, 5)).isTrue();
    }
}
