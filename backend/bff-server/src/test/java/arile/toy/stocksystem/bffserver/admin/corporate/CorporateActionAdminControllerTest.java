package arile.toy.stocksystem.bffserver.admin.corporate;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import arile.toy.stocksystem.bffserver.market.phase.BffServerMarketPhase;
import arile.toy.stocksystem.bffserver.market.phase.BffServerMarketPhaseRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DisplayName("[Controller] 관리자 기업 행위 전달 테스트")
class CorporateActionAdminControllerTest {

    private MockRestServiceServer server;
    private BffServerMarketPhaseRegistry phaseRegistry;
    private CorporateActionAdminController sut;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        phaseRegistry = mock(BffServerMarketPhaseRegistry.class);
        given(phaseRegistry.getGlobalPhase()).willReturn(BffServerMarketPhase.CLOSED);
        sut = new CorporateActionAdminController(builder.build(), phaseRegistry);
        ReflectionTestUtils.setField(sut, "baseUrl", "http://account");
    }

    @Test
    @DisplayName("장이 끝났으면 account-server 에 그대로 전달하고 결과를 돌려준다")
    void forward() {
        server.expect(requestTo("http://account/internal/corporate-actions/split"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.fromShares").value(1))
                .andExpect(jsonPath("$.toShares").value(5))
                .andRespond(withSuccess("{\"actionId\":\"a1\",\"affectedUsers\":3}", MediaType.APPLICATION_JSON));

        var response = sut.split(new CorporateActionAdminController.SplitRequest("a1", "005930", 1, 5, 14_000));

        assertThat(response.getBody()).containsEntry("affectedUsers", 3);
        server.verify();
    }

    @Test
    @DisplayName("장중이면 409, 배치 중(409)·입력 오류(400)·그 밖의 오류(503)를 알기 쉬운 메시지로")
    void errors() {
        given(phaseRegistry.getGlobalPhase()).willReturn(BffServerMarketPhase.OPEN);
        assertThatThrownBy(() -> sut.dividend(new CorporateActionAdminController.DividendRequest("d1", "005930", 361)))
                .isInstanceOfSatisfying(ClientErrorException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));

        given(phaseRegistry.getGlobalPhase()).willReturn(BffServerMarketPhase.CLOSED);
        server.expect(requestTo("http://account/internal/corporate-actions/dividend")).andRespond(withStatus(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> sut.dividend(new CorporateActionAdminController.DividendRequest("d1", "005930", 361)))
                .isInstanceOfSatisfying(ClientErrorException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));
        server.reset();

        server.expect(requestTo("http://account/internal/corporate-actions/dividend")).andRespond(withStatus(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> sut.dividend(new CorporateActionAdminController.DividendRequest("d1", "005930", 361)))
                .isInstanceOfSatisfying(ClientErrorException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
        server.reset();

        server.expect(requestTo("http://account/internal/corporate-actions/dividend")).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        assertThatThrownBy(() -> sut.dividend(new CorporateActionAdminController.DividendRequest("d1", "005930", 361)))
                .isInstanceOfSatisfying(ClientErrorException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }
}
