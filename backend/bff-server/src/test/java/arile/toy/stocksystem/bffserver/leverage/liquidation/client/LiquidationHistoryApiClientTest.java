package arile.toy.stocksystem.bffserver.leverage.liquidation.client;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class LiquidationHistoryApiClientTest {

    private static final String BASE_URL = "http://account-server";

    /** account-server LiquidationHistoryResponse 모양 */
    private static final String RESPONSE_JSON = """
            {"items": [{"liquidationId": 7, "stockCode": "005930", "leverageRatio": "X2",
                        "liquidatedQuantity": 10, "settlementPrice": 48000, "proceeds": 480000,
                        "repaidLoanAmount": 500000, "shortfall": 20000,
                        "liquidatedAt": "2026-12-30T11:10:00Z"}],
             "hasNext": true}
            """;

    private MockRestServiceServer server;
    private LiquidationHistoryApiClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new LiquidationHistoryApiClient(builder.build());
        ReflectionTestUtils.setField(client, "baseUrl", BASE_URL);
    }

    @Test
    @DisplayName("사용자별 청산 내역 경로로 페이지·개수를 붙여 요청하고 응답을 그대로 읽는다")
    void getHistory() {
        server.expect(requestTo(BASE_URL + "/internal/leverage/user1/liquidations?page=1&size=20"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(RESPONSE_JSON, MediaType.APPLICATION_JSON));

        var response = client.getHistory("user1", 1, 20);

        assertThat(response).isNotNull();
        assertThat(response.hasNext()).isTrue();
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.stockCode()).isEqualTo("005930");
            assertThat(item.leverageRatio()).isEqualTo("X2");
            assertThat(item.shortfall()).isEqualTo(20_000L);
            assertThat(item.liquidatedAt()).isEqualTo(Instant.parse("2026-12-30T11:10:00Z"));
        });
        server.verify();
    }

    @Test
    @DisplayName("조회 개수는 100으로 제한하고 음수 페이지는 0으로 보정해 요청한다")
    void sizeAndPageBounded() {
        server.expect(requestTo(BASE_URL + "/internal/leverage/user1/liquidations?page=0&size=100"))
                .andRespond(withSuccess("{\"items\": [], \"hasNext\": false}", MediaType.APPLICATION_JSON));

        assertThat(client.getHistory("user1", -1, 1_000_000)).isNotNull();

        server.verify();
    }

    @Test
    @DisplayName("account-server 호출이 실패하면 null을 반환한다")
    void serverError_returnsNull() {
        server.expect(requestTo(BASE_URL + "/internal/leverage/user1/liquidations?page=0&size=20"))
                .andRespond(withServerError());

        assertThat(client.getHistory("user1", 0, 20)).isNull();
    }
}
