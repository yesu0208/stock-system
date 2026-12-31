package arile.toy.stocksystem.accountserver.useraccount.controller;

import arile.toy.stocksystem.accountserver.batch.entity.BatchStep;
import arile.toy.stocksystem.accountserver.batch.service.BatchRunService;
import arile.toy.stocksystem.accountserver.leverage.service.LeveragePositionSettleService;
import arile.toy.stocksystem.accountserver.trade.event.subscriber.TradeStreamDrainWaiter;
import arile.toy.stocksystem.accountserver.useraccount.service.UserAccountService;
import arile.toy.stocksystem.accountserver.userstock.service.UserStockService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.BDDMockito;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.Set;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AccountSettleController.class)
@ActiveProfiles("test")
class AccountSettleControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private UserAccountService userAccountService;

    @MockitoBean
    private UserStockService userStockService;

    @MockitoBean
    private LeveragePositionSettleService leveragePositionSettleService;

    @MockitoBean
    private TradeStreamDrainWaiter tradeStreamDrainWaiter;

    @MockitoBean
    private BatchRunService batchRunService;

    @Test
    @DisplayName("POST /internal/accounts/settle: 요청한 사용자들의 현금 → 주식 → 레버리지 순으로 정산한다")
    void settle() throws Exception {
        Set<String> usernames = Set.of("user1", "user2");

        mockMvc.perform(post("/internal/accounts/settle")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"usernames": ["user1", "user2"]}
                                """))
                .andExpect(status().isOk())
                .andExpect(content().string(""));

        // 체결 반영 스트림 소진을 먼저 기다린 뒤 정산
        InOrder inOrder = inOrder(tradeStreamDrainWaiter, userAccountService, userStockService, leveragePositionSettleService);
        inOrder.verify(tradeStreamDrainWaiter).awaitDrained(AccountSettleController.DRAIN_TIMEOUT);
        inOrder.verify(userAccountService).settleAccounts(usernames);
        inOrder.verify(userStockService).settleStocks(usernames);
        inOrder.verify(leveragePositionSettleService).settleLeveragePositions(usernames);
    }

    @Test
    @DisplayName("POST /internal/accounts/settle: 요청 본문이 없으면 400을 반환하고 정산하지 않는다")
    void settle_withoutBody_returnsBadRequest() throws Exception {
        mockMvc.perform(post("/internal/accounts/settle")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(userAccountService, userStockService, leveragePositionSettleService);
    }

    @Test
    @DisplayName("POST /internal/accounts/settle-all: 전체 사용자를 현금 → 주식 → 레버리지 순으로 정산한다")
    void settleAll() throws Exception {
        mockMvc.perform(post("/internal/accounts/settle-all"))
                .andExpect(status().isOk())
                .andExpect(content().string(""));

        InOrder inOrder = inOrder(tradeStreamDrainWaiter, userAccountService, userStockService, leveragePositionSettleService);
        inOrder.verify(tradeStreamDrainWaiter).awaitDrained(AccountSettleController.DRAIN_TIMEOUT);
        inOrder.verify(userAccountService).settleAllAccounts();
        inOrder.verify(userStockService).settleAllStocks();
        inOrder.verify(leveragePositionSettleService).settleAllLeveragePositions();
    }

    @Test
    @DisplayName("전체 정산이 끝나면 오늘 SETTLE 완료를 기록한다 (부분 정산은 기록하지 않음)")
    void settleAll_marksSettleDone() throws Exception {
        LocalDate today = LocalDate.of(2026, 12, 24);
        BDDMockito.given(batchRunService.today()).willReturn(today);

        mockMvc.perform(post("/internal/accounts/settle-all")).andExpect(status().isOk());

        InOrder inOrder = inOrder(leveragePositionSettleService, batchRunService);
        inOrder.verify(leveragePositionSettleService).settleAllLeveragePositions();
        inOrder.verify(batchRunService).markDone(today, BatchStep.SETTLE);

        mockMvc.perform(post("/internal/accounts/settle")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"usernames\":[\"user1\"]}"))
                .andExpect(status().isOk());
        Mockito.verify(batchRunService, Mockito.times(1)).markDone(ArgumentMatchers.any(), ArgumentMatchers.any());
    }
}
