package arile.toy.stocksystem.accountserver.useraccount.controller;

import arile.toy.stocksystem.accountserver.leverage.dto.LeverageRatio;
import arile.toy.stocksystem.accountserver.leverage.service.LeveragePositionApplyService;
import arile.toy.stocksystem.accountserver.useraccount.event.publisher.AccountUpdateEventPublisher;
import arile.toy.stocksystem.accountserver.useraccount.repository.AccountBalanceCommand;
import arile.toy.stocksystem.accountserver.useraccount.service.AccountStatusGuard;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.mockito.BDDMockito.given;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AccountBalanceController.class)
@ActiveProfiles("test")
class AccountBalanceControllerTest {

    private static final String USERNAME = "user1";
    private static final String STOCK_CODE = "005930";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AccountBalanceCommand accountBalanceCommand;

    @MockitoBean
    private AccountUpdateEventPublisher accountUpdateEventPublisher;

    @MockitoBean
    private LeveragePositionApplyService leveragePositionApplyService;

    @MockitoBean
    private AccountStatusGuard accountStatusGuard;

    // Mockito 기본값은 Boolean 래퍼에도 false 를 돌려주므로, '처음 온 요청(null)'을 명시
    @org.junit.jupiter.api.BeforeEach
    void givenFirstRequest() {
        given(accountBalanceCommand.findRequestResult(any())).willReturn(null);
        given(leveragePositionApplyService.findRequestResult(any())).willReturn(null);
    }

    private ResultActions postJson(String path, String body) throws Exception {
        return mockMvc.perform(post("/internal/accounts/" + USERNAME + path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private void expectSuccess(ResultActions result, boolean success) throws Exception {
        result.andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(success));
    }

    private void verifyPublished(boolean success) {
        verify(accountUpdateEventPublisher, times(success ? 1 : 0)).publish(USERNAME);
    }

    // ===== 현금 =====

    // 모든 예약·환불 요청에 requestId 를 실어 보내고, 같은 요청은 처음 결과를 그대로 돌려준다
    private static final String REQUEST_ID = "order-reserve:user1:c-1";

    @Nested
    @DisplayName("POST /{username}/reserve-cash")
    class ReserveCash {

        private static final String BODY = """
                {"amount": 70000, "requestId": "order-reserve:user1:c-1"}
                """;

        @Test
        @DisplayName("매수가 허용되지 않는 계좌 상태면 예약하지 않고 false를 반환한다")
        void whenBuyNotAllowed_returnsFalse() throws Exception {
            given(accountStatusGuard.allowBuy(USERNAME)).willReturn(false);

            expectSuccess(postJson("/reserve-cash", BODY), false);

            verify(accountBalanceCommand).findRequestResult(REQUEST_ID);
            verifyNoMoreInteractions(accountBalanceCommand);
            verifyNoInteractions(accountUpdateEventPublisher);
        }

        @ParameterizedTest(name = "예약 결과={0}")
        @ValueSource(booleans = {true, false})
        @DisplayName("현금 예약 결과를 반환하고 성공 시에만 계좌 이벤트를 발행한다")
        void reserveCash(boolean success) throws Exception {
            given(accountStatusGuard.allowBuy(USERNAME)).willReturn(true);
            given(accountBalanceCommand.reserveCash(USERNAME, 70000L, REQUEST_ID)).willReturn(success);

            expectSuccess(postJson("/reserve-cash", BODY), success);

            verifyPublished(success);
        }

        @ParameterizedTest(name = "이전 결과={0}")
        @ValueSource(booleans = {true, false})
        @DisplayName("이미 처리한 요청이면 상태 검사·예약 없이 처음 결과를 돌려준다 (응답 유실 후 재시도)")
        void whenAlreadyProcessed_returnsPreviousResult(boolean previous) throws Exception {
            given(accountBalanceCommand.findRequestResult(REQUEST_ID)).willReturn(previous);

            expectSuccess(postJson("/reserve-cash", BODY), previous);

            verify(accountBalanceCommand, never()).reserveCash(anyString(), anyLong(), anyString());
            verifyNoInteractions(accountStatusGuard, accountUpdateEventPublisher);
        }
    }

    @ParameterizedTest(name = "환불 결과={0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("POST /{username}/refund-cash: 예약 현금을 환불하고 성공 시에만 이벤트를 발행한다")
    void refundCash(boolean success) throws Exception {
        // 예약 시각(reservedAt)을 함께 넘김 → 마지막 정산 이전 예약이면 account 가 잔고를 건드리지 않음
        given(accountBalanceCommand.refundReservedCash(USERNAME, 30000L, "order:1:cancel-refund", 1_766_000_000_000L))
                .willReturn(success);

        expectSuccess(postJson("/refund-cash", """
                {"amount": 30000, "requestId": "order:1:cancel-refund", "reservedAt": 1766000000000}
                """), success);

        verifyPublished(success);
        verifyNoInteractions(accountStatusGuard);
    }

    // ===== 현물 주식 =====

    @Nested
    @DisplayName("POST /{username}/reserve-stock")
    class ReserveStock {

        private static final String BODY = """
                {"stockCode": "005930", "quantity": 10, "requestId": "order-reserve:user1:c-1"}
                """;

        @Test
        @DisplayName("매도가 허용되지 않는 계좌 상태면 예약하지 않고 false를 반환한다")
        void whenSellNotAllowed_returnsFalse() throws Exception {
            given(accountStatusGuard.allowSell(USERNAME)).willReturn(false);

            expectSuccess(postJson("/reserve-stock", BODY), false);

            verify(accountBalanceCommand).findRequestResult(REQUEST_ID);
            verifyNoMoreInteractions(accountBalanceCommand);
            verifyNoInteractions(accountUpdateEventPublisher);
        }

        @ParameterizedTest(name = "예약 결과={0}")
        @ValueSource(booleans = {true, false})
        @DisplayName("주식 예약 결과를 반환하고 성공 시에만 계좌 이벤트를 발행한다")
        void reserveStock(boolean success) throws Exception {
            given(accountStatusGuard.allowSell(USERNAME)).willReturn(true);
            given(accountBalanceCommand.reserveStock(USERNAME, STOCK_CODE, 10, REQUEST_ID)).willReturn(success);

            expectSuccess(postJson("/reserve-stock", BODY), success);

            verifyPublished(success);
        }

        @Test
        @DisplayName("이미 처리한 요청이면 처음 결과를 그대로 돌려준다")
        void whenAlreadyProcessed_returnsPreviousResult() throws Exception {
            given(accountBalanceCommand.findRequestResult(REQUEST_ID)).willReturn(true);

            expectSuccess(postJson("/reserve-stock", BODY), true);

            verify(accountBalanceCommand, never()).reserveStock(anyString(), anyString(), anyInt(), anyString());
            verifyNoInteractions(accountStatusGuard, accountUpdateEventPublisher);
        }
    }

    @ParameterizedTest(name = "환불 결과={0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("POST /{username}/refund-stock: 예약 주식을 환불하고 성공 시에만 이벤트를 발행한다")
    void refundStock(boolean success) throws Exception {
        given(accountBalanceCommand.refundReservedStock(USERNAME, STOCK_CODE, 4, "order:1:cancel-refund", null))
                .willReturn(success);

        expectSuccess(postJson("/refund-stock", """
                {"stockCode": "005930", "quantity": 4, "requestId": "order:1:cancel-refund"}
                """), success);

        verifyPublished(success);
        verifyNoInteractions(accountStatusGuard);
    }

    // ===== 레버리지 주식 =====

    @Nested
    @DisplayName("POST /{username}/reserve-leverage-stock")
    class ReserveLeverageStock {

        private static final String BODY = """
                {"stockCode": "005930", "leverageRatio": "X2", "quantity": 5, "requestId": "order-reserve:user1:c-1"}
                """;

        @Test
        @DisplayName("매도가 허용되지 않는 계좌 상태면 예약하지 않고 false를 반환한다")
        void whenSellNotAllowed_returnsFalse() throws Exception {
            given(accountStatusGuard.allowSell(USERNAME)).willReturn(false);

            expectSuccess(postJson("/reserve-leverage-stock", BODY), false);

            verify(leveragePositionApplyService).findRequestResult(REQUEST_ID);
            verifyNoMoreInteractions(leveragePositionApplyService);
            verifyNoInteractions(accountUpdateEventPublisher);
        }

        @ParameterizedTest(name = "예약 결과={0}")
        @ValueSource(booleans = {true, false})
        @DisplayName("문자열 배율을 LeverageRatio로 변환해 예약하고 성공 시에만 이벤트를 발행한다")
        void reserveLeverageStock(boolean success) throws Exception {
            given(accountStatusGuard.allowSell(USERNAME)).willReturn(true);
            given(leveragePositionApplyService.reserveLeverageStock(
                    USERNAME, STOCK_CODE, LeverageRatio.X2, 5, REQUEST_ID)).willReturn(success);

            expectSuccess(postJson("/reserve-leverage-stock", BODY), success);

            verifyPublished(success);
        }

        @Test
        @DisplayName("이미 예약된 요청의 재시도는 계좌 상태가 바뀌었어도 처음 결과(성공)를 돌려준다")
        void whenAlreadyProcessed_returnsPreviousResult() throws Exception {
            given(leveragePositionApplyService.findRequestResult(REQUEST_ID)).willReturn(true);

            expectSuccess(postJson("/reserve-leverage-stock", BODY), true);

            verify(leveragePositionApplyService, never()).reserveLeverageStock(
                    anyString(), anyString(), any(LeverageRatio.class), anyInt(), anyString());
            verifyNoInteractions(accountStatusGuard, accountUpdateEventPublisher);
        }
    }

    @ParameterizedTest(name = "환불 결과={0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("POST /{username}/refund-leverage-stock: 레버리지 예약 수량을 환불하고 성공 시에만 이벤트를 발행한다")
    void refundLeverageStock(boolean success) throws Exception {
        given(leveragePositionApplyService.refundReservedLeverageStock(
                USERNAME, STOCK_CODE, LeverageRatio.X1_5, 2, "order:1:cancel-refund", null)).willReturn(success);

        expectSuccess(postJson("/refund-leverage-stock", """
                {"stockCode": "005930", "leverageRatio": "X1_5", "quantity": 2, "requestId": "order:1:cancel-refund"}
                """), success);

        verifyPublished(success);
        verifyNoInteractions(accountStatusGuard);
    }

    // ===== 결과를 모르는 예약 무효화 =====

    @Nested
    @DisplayName("POST /{username}/void-reservation")
    class VoidReservation {

        @Test
        @DisplayName("현금 예약 무효화는 Redis Lua 로 처리한다")
        void voidCash() throws Exception {
            given(accountBalanceCommand.voidCashReservation(USERNAME, 70000L, REQUEST_ID, 1_766_000_000_000L)).willReturn(true);

            expectSuccess(postJson("/void-reservation", """
                    {"requestId": "order-reserve:user1:c-1", "type": "CASH", "amount": 70000, "reservedAt": 1766000000000}
                    """), true);

            verifyPublished(true);
            verifyNoInteractions(accountStatusGuard, leveragePositionApplyService);
        }

        @Test
        @DisplayName("현물 수량 예약 무효화는 종목코드·수량을 넘긴다")
        void voidStock() throws Exception {
            given(accountBalanceCommand.voidStockReservation(USERNAME, STOCK_CODE, 10, REQUEST_ID, null)).willReturn(true);

            expectSuccess(postJson("/void-reservation", """
                    {"requestId": "order-reserve:user1:c-1", "type": "STOCK", "stockCode": "005930", "quantity": 10}
                    """), true);
        }

        @Test
        @DisplayName("레버리지 수량 예약 무효화는 DB 서비스로 넘긴다")
        void voidLeverageStock() throws Exception {
            given(leveragePositionApplyService.voidLeverageStockReservation(
                    USERNAME, STOCK_CODE, LeverageRatio.X2, 5, REQUEST_ID, null)).willReturn(true);

            expectSuccess(postJson("/void-reservation", """
                    {"requestId": "order-reserve:user1:c-1", "type": "LEVERAGE_STOCK",
                     "stockCode": "005930", "leverageRatio": "X2", "quantity": 5}
                    """), true);

            verifyNoInteractions(accountBalanceCommand);
        }
    }
}
