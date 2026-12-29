package arile.toy.stocksystem.stockserver.useraccount.client;

import arile.toy.stocksystem.stockserver.order.dto.LeverageRatio;
import arile.toy.stocksystem.stockserver.useraccount.client.AccountApiClient.CallResult;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandOutboxEntity;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandRecorder;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DisplayName("[Client] 계좌 서버 API 클라이언트 테스트")
class AccountApiClientTest {

    private static final String BASE_URL = "http://account";

    private MockRestServiceServer server;
    private AccountCommandRecorder accountCommandRecorder;
    private AccountApiClient sut;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        accountCommandRecorder = mock(AccountCommandRecorder.class);
        sut = new AccountApiClient(builder.build(), accountCommandRecorder);
        ReflectionTestUtils.setField(sut, "baseUrl", BASE_URL);
    }

    // 모든 예약 요청에 requestId 를 실어 보냄 (account-server 가 같은 요청은 한 번만 반영)
    @DisplayName("예약 요청은 경로·본문(requestId 포함)을 보내고 응답의 success를 돌려준다")
    @Test
    void whenReserving_thenPostsWithRequestIdAndReturnsSuccess() {
        expectPost("/internal/accounts/user/reserve-cash", "{\"amount\":700105,\"requestId\":\"r-1\"}", true);
        expectPost("/internal/accounts/user/reserve-stock",
                "{\"stockCode\":\"005930\",\"quantity\":10,\"requestId\":\"r-2\"}", false);
        expectPost("/internal/accounts/user/reserve-leverage-stock",
                "{\"stockCode\":\"005930\",\"leverageRatio\":\"X2\",\"quantity\":10,\"requestId\":\"r-3\"}", true);

        assertThat(sut.reserveCash("user", 700_105L, "r-1")).isTrue();
        assertThat(sut.reserveStock("user", "005930", LeverageRatio.SPOT, 10, "r-2")).isFalse();
        assertThat(sut.reserveStock("user", "005930", LeverageRatio.X2, 10, "r-3")).isTrue();
        server.verify();
        // 거절(false)은 확정 결과라 무효화할 필요가 없음
        verifyNoInteractions(accountCommandRecorder);
    }

    @DisplayName("서버 오류가 계속되면 같은 requestId 로 재시도한 뒤, 결과를 모르는 예약으로 보고 무효화를 기록하고 false")
    @Test
    void givenServerErrorsUntilGiveUp_whenReserving_thenRecordsVoidAndReturnsFalse() {
        server.expect(ExpectedCount.times(AccountApiClient.MAX_ATTEMPTS),
                        requestTo(BASE_URL + "/internal/accounts/user/reserve-cash"))
                .andExpect(content().json("{\"amount\":1,\"requestId\":\"r-1\"}"))
                .andRespond(withServerError());

        assertThat(sut.reserveCash("user", 1L, "r-1")).isFalse();

        server.verify();
        verify(accountCommandRecorder).recordVoidCash(eq("r-1"), eq("user"), eq(1L), any());
    }

    @DisplayName("재시도 중 성공하면 무효화하지 않는다")
    @Test
    void givenTransientError_whenReserving_thenRetriesAndSucceeds() {
        server.expect(requestTo(BASE_URL + "/internal/accounts/user/reserve-stock")).andRespond(withServerError());
        expectPost("/internal/accounts/user/reserve-stock",
                "{\"stockCode\":\"005930\",\"quantity\":10,\"requestId\":\"r-1\"}", true);

        assertThat(sut.reserveStock("user", "005930", 10, "r-1")).isTrue();

        server.verify();
        verify(accountCommandRecorder, never()).recordVoidStock(anyString(), anyString(), anyString(), any(), anyInt(), any());
    }

    @DisplayName("4xx 는 요청 자체가 잘못된 것이므로 재시도·무효화 없이 거절로 확정한다")
    @Test
    void givenClientError_whenReserving_thenRejectedWithoutVoid() {
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/internal/accounts/user/reserve-cash"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST));

        assertThat(sut.reserveCash("user", 1L, "r-1")).isFalse();

        server.verify();
        verify(accountCommandRecorder, never()).recordVoidCash(anyString(), anyString(), anyLong(), any());
    }

    @DisplayName("응답 본문이 없으면 false를 돌려준다")
    @Test
    void givenNullBody_whenReserving_thenFalse() {
        server.expect(requestTo(BASE_URL + "/internal/accounts/user/reserve-cash"))
                .andRespond(withSuccess("null", MediaType.APPLICATION_JSON));

        assertThat(sut.reserveCash("user", 100L, "r-1")).isFalse();
        server.verify();
    }

    // ---------------------------------------------------------------- outbox 명령 전송

    @DisplayName("환불 명령은 outbox 의 requestId 를 그대로 실어 보낸다")
    @Test
    void whenSendingRefunds_thenPostsWithRequestId() {
        expectPost("/internal/accounts/user/refund-cash", "{\"amount\":100,\"requestId\":\"order:1:cancel-refund\"}", true);
        expectPost("/internal/accounts/user/refund-stock",
                "{\"stockCode\":\"005930\",\"quantity\":10,\"requestId\":\"order:2:cancel-refund\"}", true);
        expectPost("/internal/accounts/user/refund-leverage-stock",
                "{\"stockCode\":\"005930\",\"leverageRatio\":\"X2\",\"quantity\":10,\"requestId\":\"order:3:cancel-refund\"}", false);

        assertThat(sut.send(command("order:1:cancel-refund", AccountCommandType.REFUND_CASH, null, null, 100L, null)))
                .isEqualTo(CallResult.SUCCESS);
        assertThat(sut.send(command("order:2:cancel-refund", AccountCommandType.REFUND_STOCK, "005930", null, null, 10)))
                .isEqualTo(CallResult.SUCCESS);
        assertThat(sut.send(command("order:3:cancel-refund", AccountCommandType.REFUND_LEVERAGE_STOCK, "005930", "X2", null, 10)))
                .isEqualTo(CallResult.REJECTED);
        server.verify();
    }

    @DisplayName("무효화 명령은 원래 예약의 requestId(':void' 제외)와 유형을 보낸다")
    @Test
    void whenSendingVoids_thenPostsOriginalReserveRequestId() {
        expectPost("/internal/accounts/user/void-reservation",
                "{\"requestId\":\"order-reserve:user:c-1\",\"type\":\"CASH\",\"amount\":700105}", true);
        expectPost("/internal/accounts/user/void-reservation",
                "{\"requestId\":\"r-9\",\"type\":\"LEVERAGE_STOCK\",\"stockCode\":\"005930\",\"quantity\":3,\"leverageRatio\":\"X2\"}", true);

        assertThat(sut.send(command("order-reserve:user:c-1:void", AccountCommandType.VOID_CASH, null, null, 700_105L, null)))
                .isEqualTo(CallResult.SUCCESS);
        assertThat(sut.send(command("r-9:void", AccountCommandType.VOID_LEVERAGE_STOCK, "005930", "X2", null, 3)))
                .isEqualTo(CallResult.SUCCESS);
        server.verify();
    }

    @DisplayName("예약 시각이 있으면 epoch ms 로 함께 보낸다")
    @Test
    void whenSendingWithReservedAt_thenIncludesEpochMillis() {
        expectPost("/internal/accounts/user/refund-cash",
                "{\"amount\":100,\"requestId\":\"order:1:cancel-refund\",\"reservedAt\":1766000000000}", true);

        AccountCommandOutboxEntity command = AccountCommandOutboxEntity.of("order:1:cancel-refund",
                AccountCommandType.REFUND_CASH, "user", null, null, 100L, null,
                java.time.Instant.ofEpochMilli(1_766_000_000_000L));

        assertThat(sut.send(command)).isEqualTo(CallResult.SUCCESS);
        server.verify();
    }

    @DisplayName("전송 오류가 계속되면 UNKNOWN 을 돌려줘 outbox 전송기가 나중에 다시 보내게 한다")
    @Test
    void givenServerErrors_whenSending_thenUnknown() {
        server.expect(ExpectedCount.times(AccountApiClient.MAX_ATTEMPTS),
                        requestTo(BASE_URL + "/internal/accounts/user/refund-cash"))
                .andRespond(withServerError());

        assertThat(sut.send(command("order:1:cancel-refund", AccountCommandType.REFUND_CASH, null, null, 100L, null)))
                .isEqualTo(CallResult.UNKNOWN);
        server.verify();
    }

    // ---------------------------------------------------------------- 정산

    @DisplayName("정산 요청을 보내고, 실패해도 예외를 던지지 않는다")
    @Test
    void whenSettling_thenPostsAndSwallowsErrors() {
        server.expect(requestTo(BASE_URL + "/internal/accounts/settle"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"usernames\":[\"user\"]}"))
                .andRespond(withSuccess());
        server.expect(requestTo(BASE_URL + "/internal/accounts/settle-all"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess());
        server.expect(requestTo(BASE_URL + "/internal/accounts/settle-all")).andRespond(withServerError());

        sut.settle(Set.of("user"));
        sut.settleAll();
        assertThatNoException().isThrownBy(() -> sut.settleAll());
        server.verify();
    }

    @DisplayName("정산 요청은 정산 전용 클라이언트(긴 읽기 타임아웃)로 보낸다")
    @Test
    void settlementUsesDedicatedClient() {
        RestClient.Builder settlementBuilder = RestClient.builder();
        MockRestServiceServer settlementServer = MockRestServiceServer.bindTo(settlementBuilder).build();
        RestClient.Builder mainBuilder = RestClient.builder();
        MockRestServiceServer mainServer = MockRestServiceServer.bindTo(mainBuilder).build();
        AccountApiClient client = new AccountApiClient(mainBuilder.build(), settlementBuilder.build(), accountCommandRecorder);
        ReflectionTestUtils.setField(client, "baseUrl", BASE_URL);
        settlementServer.expect(requestTo(BASE_URL + "/internal/accounts/settle-all")).andRespond(withSuccess());
        settlementServer.expect(requestTo(BASE_URL + "/internal/accounts/settle")).andRespond(withSuccess());

        client.settleAll();
        client.settle(Set.of("user"));

        settlementServer.verify();
        mainServer.verify();   // 기본 클라이언트로는 아무 요청도 나가지 않음
    }

    @DisplayName("정산 요청이 서버 오류로 실패해도 예외를 던지지 않는다")
    @Test
    void givenServerError_whenSettling_thenNoException() {
        server.expect(requestTo(BASE_URL + "/internal/accounts/settle"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withServerError());

        assertThatNoException().isThrownBy(() -> sut.settle(Set.of("user")));
        server.verify();
    }

    private static AccountCommandOutboxEntity command(String requestId, AccountCommandType type, String stockCode,
                                                      String leverageRatio, Long amount, Integer quantity) {
        return AccountCommandOutboxEntity.of(requestId, type, "user", stockCode, leverageRatio, amount, quantity);
    }

    private void expectPost(String path, String body, boolean success) {
        server.expect(requestTo(BASE_URL + path))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json(body))
                .andRespond(withSuccess("{\"success\":" + success + "}", MediaType.APPLICATION_JSON));
    }
}
