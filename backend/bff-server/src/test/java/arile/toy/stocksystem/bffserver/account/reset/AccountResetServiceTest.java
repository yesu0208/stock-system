package arile.toy.stocksystem.bffserver.account.reset;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import arile.toy.stocksystem.bffserver.market.phase.BffServerMarketPhase;
import arile.toy.stocksystem.bffserver.market.phase.BffServerMarketPhaseRegistry;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DisplayName("[Service] bff 계좌 초기화 확인 테스트")
class AccountResetServiceTest {

    private static final String URL = "http://account/internal/accounts/u1/reset";

    private MockRestServiceServer server;
    private HashOperations<String, Object, Object> hashOps;
    private BffServerMarketPhaseRegistry phaseRegistry;
    private AccountResetService sut;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        hashOps = mock(HashOperations.class);
        given(redis.<Object, Object>opsForHash()).willReturn(hashOps);
        given(hashOps.size(anyString())).willReturn(0L);
        phaseRegistry = mock(BffServerMarketPhaseRegistry.class);
        given(phaseRegistry.getGlobalPhase()).willReturn(BffServerMarketPhase.CLOSED);
        sut = new AccountResetService(builder.build(), redis, phaseRegistry);
        ReflectionTestUtils.setField(sut, "baseUrl", "http://account");
    }

    private static void assertStatus(Runnable call, HttpStatus status) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(ClientErrorException.class,
                e -> Assertions.assertThat(e.getStatus()).isEqualTo(status));
    }

    @Test
    @DisplayName("장이 끝났고 미체결이 없으면 account-server 에 초기화를 요청한다")
    void reset_ok() {
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST)).andRespond(withSuccess());

        assertThatNoException().isThrownBy(() -> sut.reset("u1"));
        server.verify();
    }

    @Test
    @DisplayName("장중(CLOSED 가 아님)이면 409, 요청하지 않는다")
    void marketNotClosed() {
        given(phaseRegistry.getGlobalPhase()).willReturn(BffServerMarketPhase.AFTER);

        assertStatus(() -> sut.reset("u1"), HttpStatus.CONFLICT);
        server.verify();
    }

    @Test
    @DisplayName("미체결 주문·자동주문·트레일링·OTOCO 중 하나라도 있으면 409")
    void openItems() {
        given(hashOps.size("user:otoco:u1")).willReturn(1L);

        assertStatus(() -> sut.reset("u1"), HttpStatus.CONFLICT);
    }

    @Test
    @DisplayName("account-server 응답: 404 → 404, 409(배치 중) → 409, 그 밖의 오류 → 503")
    void downstreamErrors() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        assertStatus(() -> sut.reset("u1"), HttpStatus.NOT_FOUND);
        server.reset();

        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.CONFLICT));
        assertStatus(() -> sut.reset("u1"), HttpStatus.CONFLICT);
        server.reset();

        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        assertStatus(() -> sut.reset("u1"), HttpStatus.SERVICE_UNAVAILABLE);
    }
}
