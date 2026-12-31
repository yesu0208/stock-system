package arile.toy.stocksystem.stockserver.external.stock.approvalkey;

import arile.toy.stocksystem.stockserver.exception.ApprovalKeyIssuanceException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ApprovalKeyServiceTest {

    private static final String URL = "https://api.example.com/oauth2/Approval";

    private MockRestServiceServer server;
    private ApprovalKeyService sut;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        sut = new ApprovalKeyService(builder.build());
        ReflectionTestUtils.setField(sut, "appKey", "key");
        ReflectionTestUtils.setField(sut, "appSecret", "secret");
        ReflectionTestUtils.setField(sut, "approvalKeyUrl", URL);
    }

    @DisplayName("승인키가 정상 응답되면, 승인키를 반환한다.")
    @Test
    void givenValidResponse_whenIssuing_thenReturnsKey() {
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.grant_type").value("client_credentials"))
                .andExpect(jsonPath("$.appkey").value("key"))
                .andExpect(jsonPath("$.secretkey").value("secret"))
                .andRespond(withSuccess("{\"approval_key\":\"abc\"}", MediaType.APPLICATION_JSON));

        assertThat(sut.issueApprovalKey()).isEqualTo("abc");
        server.verify();
    }

    @DisplayName("응답이 없거나 승인키가 없으면, 예외를 던진다.")
    @ParameterizedTest
    @ValueSource(strings = {"null", "{}"})
    void givenNoResponseOrNoKey_whenIssuing_thenThrows(String body) {
        server.expect(requestTo(URL))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> sut.issueApprovalKey())
                .isInstanceOf(ApprovalKeyIssuanceException.class)
                .hasMessage("approval_key issue failed.");
    }

    // 승인키 재사용
    @DisplayName("승인키는 12시간 동안 재사용하고, 버리거나 12시간이 지나면 새로 발급한다")
    @Test
    void whenGettingApprovalKey_thenCachesForTwelveHours() {
        server.expect(ExpectedCount.times(3), requestTo(URL))
                .andRespond(withSuccess("{\"approval_key\":\"abc\"}", MediaType.APPLICATION_JSON));
        Instant start = Instant.parse("2026-12-24T00:00:00Z");
        sut.clock = Clock.fixed(start, ZoneOffset.UTC);

        assertThat(sut.getApprovalKey()).isEqualTo("abc");   // 발급 1
        assertThat(sut.getApprovalKey()).isEqualTo("abc");   // 캐시

        sut.invalidate();
        assertThat(sut.getApprovalKey()).isEqualTo("abc");   // 발급 2

        sut.clock = Clock.fixed(start.plus(Duration.ofHours(11)), ZoneOffset.UTC);
        assertThat(sut.getApprovalKey()).isEqualTo("abc");   // 캐시 (발급 2 로부터 11시간)

        sut.clock = Clock.fixed(start.plus(Duration.ofHours(12)), ZoneOffset.UTC);
        assertThat(sut.getApprovalKey()).isEqualTo("abc");   // 발급 3

        server.verify();
    }

    @DisplayName("발급에 실패하면 캐시하지 않고 예외를 그대로 던진다")
    @Test
    void givenIssueFailure_whenGettingApprovalKey_thenThrowsAndDoesNotCache() {
        server.expect(requestTo(URL)).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL)).andRespond(withSuccess("{\"approval_key\":\"abc\"}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> sut.getApprovalKey()).isInstanceOf(ApprovalKeyIssuanceException.class);
        assertThat(sut.getApprovalKey()).isEqualTo("abc");
        server.verify();
    }
}
