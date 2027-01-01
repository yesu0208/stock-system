package arile.toy.stocksystem.accountserver.leverage.controller;

import arile.toy.stocksystem.accountserver.leverage.dto.LeverageRatio;
import arile.toy.stocksystem.accountserver.leverage.dto.LiquidationHistoryItem;
import arile.toy.stocksystem.accountserver.leverage.dto.LiquidationHistoryResponse;
import arile.toy.stocksystem.accountserver.leverage.service.LiquidationHistoryQueryService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(LiquidationHistoryController.class)
@ActiveProfiles("test")
class LiquidationHistoryControllerTest {

    private static final String URL = "/internal/leverage/{username}/liquidations";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private LiquidationHistoryQueryService liquidationHistoryQueryService;

    @Test
    @DisplayName("파라미터가 없으면 0페이지, 20개로 조회한다")
    void defaultParams() throws Exception {
        given(liquidationHistoryQueryService.getHistory("user1", 0, 20))
                .willReturn(new LiquidationHistoryResponse(List.of(), false));

        mockMvc.perform(get(URL, "user1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    @DisplayName("페이지 조건을 서비스로 넘기고, 청산 시각은 ISO 문자열로 돌려준다")
    void withParams() throws Exception {
        given(liquidationHistoryQueryService.getHistory("user1", 1, 5))
                .willReturn(new LiquidationHistoryResponse(List.of(new LiquidationHistoryItem(
                        7L, "005930", LeverageRatio.X2, 10, 48_000L, 480_000L, 500_000L, 20_000L,
                        Instant.parse("2026-12-30T11:10:00Z"))), true));

        mockMvc.perform(get(URL, "user1").param("page", "1").param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].liquidationId").value(7))
                .andExpect(jsonPath("$.items[0].stockCode").value("005930"))
                .andExpect(jsonPath("$.items[0].leverageRatio").value("X2"))
                .andExpect(jsonPath("$.items[0].liquidatedQuantity").value(10))
                .andExpect(jsonPath("$.items[0].settlementPrice").value(48_000))
                .andExpect(jsonPath("$.items[0].repaidLoanAmount").value(500_000))
                .andExpect(jsonPath("$.items[0].shortfall").value(20_000))
                .andExpect(jsonPath("$.items[0].liquidatedAt").value("2026-12-30T11:10:00Z"))
                .andExpect(jsonPath("$.hasNext").value(true));
    }
}
