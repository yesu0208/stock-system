package arile.toy.stocksystem.stockserver.chart.token;

import arile.toy.stocksystem.stockserver.chart.StubWebClients;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.BDDMockito;
import org.mockito.Mockito;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;

@DisplayName("[Token] 차트 API 접근 토큰 관리 테스트")
class ChartApiTokenManagerTest {

    @DisplayName("발급받은 토큰을 보관하고, 응답에 토큰이 없으면 가지고 있던 토큰을 유지한다")
    @Test
    void whenRefreshing_thenStoresTokenOrKeeps() {
        List<ClientRequest> requests = new ArrayList<>();
        List<String> responses = new ArrayList<>(List.of("{\"access_token\":\"t1\"}", "{}"));
        var sut = new ChartApiTokenManager(StubWebClients.of(requests, r -> responses.remove(0)));
        ReflectionTestUtils.setField(sut, "appKey", "key");
        ReflectionTestUtils.setField(sut, "appSecret", "secret");

        sut.init();
        assertThat(sut.getAccessToken()).isEqualTo("t1");
        assertThat(requests.get(0).url().getPath()).isEqualTo("/oauth2/tokenP");

        sut.scheduledRefresh();
        assertThat(sut.getAccessToken()).isEqualTo("t1");
    }

    @DisplayName("발급 중 오류가 나도 예외를 던지지 않는다 (기동 실패 방지)")
    @Test
    void givenError_whenRefreshing_thenDoesNotThrow() {
        var sut = new ChartApiTokenManager(StubWebClients.of(r -> { throw new IllegalStateException("down"); }));

        assertThatNoException().isThrownBy(sut::init);
        assertThat(sut.getAccessToken()).isNull();
    }

    @DisplayName("응답 본문이 없으면 토큰을 갱신하지 않는다")
    @Test
    void givenNullBody_whenRefreshing_thenKeepsToken() {
        var sut = new ChartApiTokenManager(StubWebClients.of(r -> "null"));

        sut.init();

        assertThat(sut.getAccessToken()).isNull();
    }

    @DisplayName("오류 응답(4xx/5xx)이면 예외 없이 토큰을 유지한다")
    @Test
    void givenErrorStatus_whenRefreshing_thenKeepsToken() {
        var sut = new ChartApiTokenManager(statusClient(HttpStatus.INTERNAL_SERVER_ERROR, "{\"error\":\"down\"}"));

        assertThatNoException().isThrownBy(sut::init);
        assertThat(sut.getAccessToken()).isNull();
    }

    @DisplayName("요청 중 예외가 나면 예외 없이 토큰을 유지한다")
    @Test
    void givenExchangeError_whenRefreshing_thenKeepsToken() {
        WebClient client = WebClient.builder()
                .baseUrl("http://chart")
                .exchangeFunction(request -> Mono.error(new IllegalStateException("connection refused")))
                .build();
        var sut = new ChartApiTokenManager(client);

        assertThatNoException().isThrownBy(sut::init);
        assertThat(sut.getAccessToken()).isNull();
    }

    // ---- 만료 전 갱신·실패 백오프·서버 간 토큰 공유 ----

    private static final Instant NOW = Instant.parse("2026-12-24T00:00:00Z");   // 한국 09:00

    private static ChartApiTokenManager manager(List<ClientRequest> requests, Function<ClientRequest, String> responder) {
        var sut = new ChartApiTokenManager(StubWebClients.of(requests, responder));
        ReflectionTestUtils.setField(sut, "appKey", "key");
        ReflectionTestUtils.setField(sut, "appSecret", "secret");
        sut.clock = Clock.fixed(NOW, ZoneOffset.UTC);
        return sut;
    }

    private static void at(ChartApiTokenManager sut, String instant) {
        sut.clock = Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
    }

    @DisplayName("응답의 만료 일시(한국 시간)를 읽어, 만료 1시간 전까지는 다시 발급하지 않는다")
    @Test
    void whenValid_thenNoReissueUntilOneHourBeforeExpiry() {
        List<ClientRequest> requests = new ArrayList<>();
        // 만료: 한국 12-25 09:00 = UTC 12-25 00:00
        var sut = manager(requests, r -> "{\"access_token\":\"t" + (requests.size()) + "\",\"access_token_token_expired\":\"2026-12-25 09:00:00\"}");

        sut.init();
        assertThat(sut.getAccessToken()).isEqualTo("t1");

        at(sut, "2026-12-24T22:59:00Z");   // 만료 1시간 1분 전
        sut.scheduledRefresh();
        assertThat(requests).hasSize(1);

        at(sut, "2026-12-24T23:01:00Z");   // 만료 59분 전 → 갱신
        sut.scheduledRefresh();
        assertThat(requests).hasSize(2);
        assertThat(sut.getAccessToken()).isEqualTo("t2");
    }

    @DisplayName("만료 정보: 만료 일시 → expires_in(초) → 기본 23시간 순서로 정한다")
    @Test
    void expiryOf() {
        assertThat(ChartApiTokenManager.expiryOf(new ChartApiTokenResponse("t", "Bearer", 86_400L, "2026-12-25 09:00:00"), NOW))
                .isEqualTo(Instant.parse("2026-12-25T00:00:00Z"));
        assertThat(ChartApiTokenManager.expiryOf(new ChartApiTokenResponse("t", "Bearer", 3_600L, "bad"), NOW))
                .isEqualTo(NOW.plusSeconds(3_600));
        assertThat(ChartApiTokenManager.expiryOf(new ChartApiTokenResponse("t", "Bearer", null, null), NOW))
                .isEqualTo(NOW.plus(Duration.ofHours(23)));
    }

    @DisplayName("발급에 실패하면 1분 → 2분 → 4분 뒤에 다시 시도한다")
    @Test
    void givenFailures_thenExponentialBackoff() {
        List<ClientRequest> requests = new ArrayList<>();
        List<String> responses = new ArrayList<>(List.of("{}", "{}", "{}", "{\"access_token\":\"ok\"}"));
        var sut = manager(requests, r -> responses.remove(0));

        sut.init();                                  // 1번째 실패 → 1분 뒤
        at(sut, "2026-12-24T00:00:59Z"); sut.scheduledRefresh();
        assertThat(requests).hasSize(1);
        at(sut, "2026-12-24T00:01:00Z"); sut.scheduledRefresh();   // 2번째 실패 → 2분 뒤
        assertThat(requests).hasSize(2);
        at(sut, "2026-12-24T00:02:59Z"); sut.scheduledRefresh();
        assertThat(requests).hasSize(2);
        at(sut, "2026-12-24T00:03:00Z"); sut.scheduledRefresh();   // 3번째 실패 → 4분 뒤
        assertThat(requests).hasSize(3);
        at(sut, "2026-12-24T00:07:00Z"); sut.scheduledRefresh();   // 성공
        assertThat(requests).hasSize(4);
        assertThat(sut.getAccessToken()).isEqualTo("ok");
    }

    @SuppressWarnings("unchecked")
    private static ValueOperations<String, String> redisOps(ChartApiTokenManager sut, StringRedisTemplate redis) {
        ValueOperations<String, String> ops = Mockito.mock(ValueOperations.class);
        BDDMockito.given(redis.opsForValue()).willReturn(ops);
        sut.setRedisTemplate(redis);
        return ops;
    }

    @DisplayName("다른 서버가 Redis 에 둔 유효한 토큰이 있으면 발급하지 않고 그 토큰을 쓴다")
    @Test
    void givenSharedToken_thenUsesItWithoutIssuing() {
        List<ClientRequest> requests = new ArrayList<>();
        var sut = manager(requests, r -> "{\"access_token\":\"mine\"}");
        StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        var ops = redisOps(sut, redis);
        BDDMockito.given(ops.get("kis:chart-api:token"))
                .willReturn("shared|" + NOW.plus(Duration.ofHours(10)).toEpochMilli());

        sut.init();

        assertThat(sut.getAccessToken()).isEqualTo("shared");
        assertThat(requests).isEmpty();
    }

    @DisplayName("공유 토큰이 없거나 곧 만료되면 락을 잡고 발급해 만료 시각까지 Redis 에 공유한다")
    @Test
    void givenNoSharedToken_thenIssuesAndShares() {
        List<ClientRequest> requests = new ArrayList<>();
        var sut = manager(requests, r -> "{\"access_token\":\"mine\",\"access_token_token_expired\":\"2026-12-25 09:00:00\"}");
        StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        var ops = redisOps(sut, redis);
        BDDMockito.given(ops.get("kis:chart-api:token"))
                .willReturn("old|" + NOW.plus(Duration.ofMinutes(30)).toEpochMilli());   // 30분 뒤 만료 → 갱신 대상
        BDDMockito.given(ops.setIfAbsent(ArgumentMatchers.eq("kis:chart-api:token:lock"),
                ArgumentMatchers.anyString(), ArgumentMatchers.eq(Duration.ofSeconds(70)))).willReturn(true);

        sut.init();

        assertThat(sut.getAccessToken()).isEqualTo("mine");
        assertThat(requests).hasSize(1);
        Mockito.verify(ops).set("kis:chart-api:token",
                "mine|" + Instant.parse("2026-12-25T00:00:00Z").toEpochMilli(), Duration.ofHours(24));
    }

    @DisplayName("다른 서버가 발급 락을 잡고 있으면 이번에는 발급하지 않는다 (다음 확인 때 공유 토큰을 읽음)")
    @Test
    void givenLockHeldByOther_thenSkips() {
        List<ClientRequest> requests = new ArrayList<>();
        var sut = manager(requests, r -> "{\"access_token\":\"mine\"}");
        StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        var ops = redisOps(sut, redis);
        BDDMockito.given(ops.setIfAbsent(ArgumentMatchers.anyString(),
                ArgumentMatchers.anyString(), ArgumentMatchers.any(Duration.class))).willReturn(false);

        sut.init();

        assertThat(requests).isEmpty();
        assertThat(sut.getAccessToken()).isNull();
    }

    @DisplayName("Redis 오류면 이 서버가 직접 발급한다")
    @Test
    void givenRedisDown_thenIssuesLocally() {
        List<ClientRequest> requests = new ArrayList<>();
        var sut = manager(requests, r -> "{\"access_token\":\"mine\"}");
        StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        var ops = redisOps(sut, redis);
        BDDMockito.given(ops.get(ArgumentMatchers.anyString())).willThrow(new QueryTimeoutException("down"));
        BDDMockito.given(ops.setIfAbsent(ArgumentMatchers.anyString(),
                ArgumentMatchers.anyString(), ArgumentMatchers.any(Duration.class)))
                .willThrow(new QueryTimeoutException("down"));
        BDDMockito.willThrow(new QueryTimeoutException("down")).given(ops)
                .set(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), ArgumentMatchers.any(Duration.class));

        assertThatNoException().isThrownBy(sut::init);

        assertThat(sut.getAccessToken()).isEqualTo("mine");
        assertThat(requests).hasSize(1);
    }

    private static WebClient statusClient(HttpStatus status, String body) {
        return WebClient.builder()
                .baseUrl("http://chart")
                .exchangeFunction(request -> Mono.just(ClientResponse.create(status)
                        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .body(body)
                        .build()))
                .build();
    }
}
