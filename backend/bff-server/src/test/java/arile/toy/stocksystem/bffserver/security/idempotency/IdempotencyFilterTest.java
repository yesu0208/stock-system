package arile.toy.stocksystem.bffserver.security.idempotency;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

class IdempotencyFilterTest {

    private static final String KEY = "7f3a9c2e-0000-4000-8000-000000000001";

    private final Map<String, String> store = new HashMap<>();
    private final Map<String, Duration> ttls = new HashMap<>();
    private StringRedisTemplate redisTemplate;
    private IdempotencyFilter filter;
    private final AtomicInteger handled = new AtomicInteger();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        doReturn(valueOps).when(redisTemplate).opsForValue();
        given(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).willAnswer(inv -> {
            boolean absent = !store.containsKey(inv.getArgument(0));
            if (absent) {
                store.put(inv.getArgument(0), inv.getArgument(1));
                ttls.put(inv.getArgument(0), inv.getArgument(2));
            }
            return absent;
        });
        given(valueOps.get(anyString())).willAnswer(inv -> store.get(inv.getArgument(0)));
        willAnswer(inv -> {
            store.put(inv.getArgument(0), inv.getArgument(1));
            ttls.put(inv.getArgument(0), inv.getArgument(2));
            return null;
        }).given(valueOps).set(anyString(), anyString(), any(Duration.class));
        given(redisTemplate.delete(anyString())).willAnswer(inv -> store.remove((String) inv.getArgument(0)) != null);
        filter = new IdempotencyFilter(redisTemplate);
        login("user1");
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void login(String username) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(username, null, AuthorityUtils.createAuthorityList("ROLE_USER")));
    }

    private static MockHttpServletRequest request(String method, String uri, String body, String key) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setContentType("application/json");
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        if (key != null) {
            request.addHeader(IdempotencyFilter.HEADER, key);
        }
        return request;
    }

    /** 컨트롤러 대신: 본문을 읽어 그대로 돌려주고 호출 횟수를 셈 */
    private FilterChain controller(int status) {
        return (req, res) -> {
            handled.incrementAndGet();
            String body = new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            HttpServletResponse response = (HttpServletResponse) res;
            response.setStatus(status);
            response.setContentType("application/json");
            response.getWriter().write("{\"echo\":" + body + ",\"n\":" + handled.get() + "}");
        };
    }

    private MockHttpServletResponse run(MockHttpServletRequest request, FilterChain chain) throws ServletException, IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    @Nested
    @DisplayName("같은 키")
    class SameKey {

        @Test
        @DisplayName("처음에는 처리하고 결과를 24시간 저장, 같은 요청이 다시 오면 처리하지 않고 같은 응답을 재생한다")
        void replay() throws Exception {
            MockHttpServletResponse first = run(request("POST", "/api/v1/otocos", "{\"q\":1}", KEY), controller(200));
            MockHttpServletResponse second = run(request("POST", "/api/v1/otocos", "{\"q\":1}", KEY), controller(200));

            assertThat(handled.get()).isEqualTo(1);
            assertThat(first.getStatus()).isEqualTo(200);
            assertThat(second.getStatus()).isEqualTo(200);
            assertThat(second.getContentAsString()).isEqualTo(first.getContentAsString()).isEqualTo("{\"echo\":{\"q\":1},\"n\":1}");
            assertThat(second.getContentType()).startsWith("application/json");
            assertThat(second.getHeader(IdempotencyFilter.REPLAYED_HEADER)).isEqualTo("true");
            assertThat(first.getHeader(IdempotencyFilter.REPLAYED_HEADER)).isNull();
            assertThat(ttls.get("idem:user1:" + KEY)).isEqualTo(Duration.ofHours(24));
        }

        @Test
        @DisplayName("결과가 확정된 4xx(예: 409)도 저장해 같은 결과를 재생한다")
        void storesConfirmedClientError() throws Exception {
            run(request("POST", "/api/v1/account/reset", "{}", KEY), controller(409));
            MockHttpServletResponse again = run(request("POST", "/api/v1/account/reset", "{}", KEY), controller(200));

            assertThat(handled.get()).isEqualTo(1);
            assertThat(again.getStatus()).isEqualTo(409);
        }

        @Test
        @DisplayName("처리 중에 같은 요청이 오면 409, 다른 요청이 오면 422")
        void inProgress() throws Exception {
            MockHttpServletResponse[] nested = new MockHttpServletResponse[2];
            FilterChain slowController = (req, res) -> {
                // 처리하는 도중에 같은 키로 두 요청이 더 옴
                nested[0] = run(request("POST", "/api/v1/otocos", "{\"q\":1}", KEY), controller(200));
                nested[1] = run(request("POST", "/api/v1/otocos", "{\"q\":2}", KEY), controller(200));
                ((HttpServletResponse) res).setStatus(200);
            };

            run(request("POST", "/api/v1/otocos", "{\"q\":1}", KEY), slowController);

            assertThat(nested[0].getStatus()).isEqualTo(409);
            assertThat(nested[1].getStatus()).isEqualTo(422);
            assertThat(handled.get()).isZero();
            assertThat(ttls.get("idem:user1:" + KEY)).isEqualTo(Duration.ofHours(24));   // 처리 중(60초) → 결과(24시간)
        }

        @Test
        @DisplayName("같은 키로 내용·경로·메서드가 다른 요청은 422 (처리하지 않음)")
        void differentRequest() throws Exception {
            run(request("POST", "/api/v1/otocos", "{\"q\":1}", KEY), controller(200));

            assertThat(run(request("POST", "/api/v1/otocos", "{\"q\":2}", KEY), controller(200)).getStatus()).isEqualTo(422);
            assertThat(run(request("POST", "/api/v1/alerts", "{\"q\":1}", KEY), controller(200)).getStatus()).isEqualTo(422);
            assertThat(run(request("PUT", "/api/v1/otocos", "{\"q\":1}", KEY), controller(200)).getStatus()).isEqualTo(422);
            assertThat(handled.get()).isEqualTo(1);
        }

        @Test
        @DisplayName("키는 사용자별: 다른 사용자가 같은 키를 써도 섞이지 않는다")
        void perUser() throws Exception {
            run(request("POST", "/api/v1/otocos", "{\"q\":1}", KEY), controller(200));
            login("user2");
            MockHttpServletResponse other = run(request("POST", "/api/v1/otocos", "{\"q\":1}", KEY), controller(200));

            assertThat(handled.get()).isEqualTo(2);
            assertThat(other.getHeader(IdempotencyFilter.REPLAYED_HEADER)).isNull();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 503, 408, 425, 428, 429})
    @DisplayName("다시 보내야 하는 응답(5xx·408·425·428·429)은 저장하지 않아, 같은 키로 다시 보내면 처리된다")
    void retryableNotStored(int status) throws Exception {
        run(request("POST", "/api/v1/account/reset", "{}", KEY), controller(status));
        MockHttpServletResponse retry = run(request("POST", "/api/v1/account/reset", "{}", KEY), controller(200));

        assertThat(handled.get()).isEqualTo(2);
        assertThat(retry.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("처리 중 예외가 나면 처리 중 표시를 지워 다시 보낼 수 있게 한다")
    void exceptionReleases() throws Exception {
        FilterChain failing = (req, res) -> {
            throw new IllegalStateException("boom");
        };
        try {
            run(request("POST", "/api/v1/otocos", "{}", KEY), failing);
        } catch (Exception ignored) {
        }

        assertThat(store).doesNotContainKey("idem:user1:" + KEY);
    }

    @Nested
    @DisplayName("적용하지 않는 요청")
    class Skip {

        @Test
        @DisplayName("키가 없거나 조회(GET)거나 /api 밖이면 그대로 처리 (저장하지 않음)")
        void passThrough() throws Exception {
            run(request("POST", "/api/v1/otocos", "{}", null), controller(200));
            run(request("GET", "/api/v1/otocos", "", KEY), controller(200));
            run(request("POST", "/actuator/health", "{}", KEY), controller(200));

            assertThat(handled.get()).isEqualTo(3);
            assertThat(store).isEmpty();
        }

        @Test
        @DisplayName("로그인하지 않은 요청은 키를 쓰지 않고 그대로 처리 (인증은 보안 필터가 맡음)")
        void anonymous() throws Exception {
            SecurityContextHolder.clearContext();

            run(request("POST", "/api/v1/otocos", "{}", KEY), controller(200));
            run(request("POST", "/api/v1/otocos", "{}", KEY), controller(200));

            assertThat(handled.get()).isEqualTo(2);
            assertThat(store).isEmpty();
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {
                "/api/v1/auth/totp/enable", "/api/v1/auth/totp/recovery-codes", "/api/v1/auth/totp/setup",
                "/api/v1/auth/step-up", "/api/v1/auth/refresh",
                "/api/v1/users/authenticate/otp", "/api/v1/users/password", "/api/v1/users"
        })
        @DisplayName("인증 API 는 키가 있어도 저장하지 않고 매번 처리 (토큰·복구 코드·OTP 비밀값을 Redis 에 남기지 않음)")
        void authApi(String uri) throws Exception {
            run(request("POST", uri, "{}", KEY), controller(200));
            run(request("POST", uri, "{}", KEY), controller(200));

            assertThat(handled.get()).isEqualTo(2);
            assertThat(store).isEmpty();
        }

        @Test
        @DisplayName("경로 중간에 users 가 있는 관리자 API 는 그대로 적용한다")
        void adminUsersPathStillApplies() throws Exception {
            run(request("POST", "/api/v1/admin/users/user2/totp-reset", "", KEY), controller(204));
            MockHttpServletResponse replayed = run(request("POST", "/api/v1/admin/users/user2/totp-reset", "", KEY), controller(204));

            assertThat(handled.get()).isEqualTo(1);
            assertThat(replayed.getHeader(IdempotencyFilter.REPLAYED_HEADER)).isEqualTo("true");
        }
    }

    @Test
    @DisplayName("키 형식이 틀리면 400 (영문·숫자·'-'·'_' 8~64자)")
    void invalidKey() throws Exception {
        MockHttpServletResponse response = run(request("POST", "/api/v1/otocos", "{}", "short"), controller(200));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString()).contains("\"status\":\"BAD_REQUEST\"");
        assertThat(run(request("POST", "/api/v1/otocos", "{}", "has space 1234"), controller(200)).getStatus()).isEqualTo(400);
        assertThat(handled.get()).isZero();
    }

    @Test
    @DisplayName("본문이 64KB 를 넘으면 413")
    void tooLarge() throws Exception {
        MockHttpServletResponse response = run(request("POST", "/api/v1/otocos", "a".repeat(64 * 1024 + 1), KEY), controller(200));

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(handled.get()).isZero();
    }

    @Test
    @DisplayName("Redis 를 쓸 수 없으면 처리하지 않고 503 ('한 번만'을 보장할 수 없으므로)")
    @SuppressWarnings("unchecked")
    void redisDown() throws Exception {
        ValueOperations<String, String> broken = mock(ValueOperations.class);
        given(broken.setIfAbsent(anyString(), anyString(), any(Duration.class))).willThrow(new IllegalStateException("down"));
        doReturn(broken).when(redisTemplate).opsForValue();

        MockHttpServletResponse response = run(request("POST", "/api/v1/otocos", "{}", KEY), controller(200));

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(handled.get()).isZero();
    }

    @Test
    @DisplayName("저장 기준: 5xx·408·425·428·429 만 제외")
    void storable() {
        assertThat(IdempotencyFilter.isStorable(200)).isTrue();
        assertThat(IdempotencyFilter.isStorable(400)).isTrue();
        assertThat(IdempotencyFilter.isStorable(409)).isTrue();
        assertThat(IdempotencyFilter.isStorable(428)).isFalse();
        assertThat(IdempotencyFilter.isStorable(502)).isFalse();
    }
}
