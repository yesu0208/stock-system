package arile.toy.stocksystem.bffserver.market.trading;

import arile.toy.stocksystem.bffserver.market.halt.TradingHaltAdminService;
import arile.toy.stocksystem.bffserver.security.config.JwtAuthenticationEntryPoint;
import arile.toy.stocksystem.bffserver.security.config.SecurityConfig;
import arile.toy.stocksystem.bffserver.security.service.JwtService;
import arile.toy.stocksystem.bffserver.security.service.TokenRevocationService;
import arile.toy.stocksystem.bffserver.sharding.StockGroupRegistry;
import arile.toy.stocksystem.bffserver.user.notifier.SlackNotifier;
import arile.toy.stocksystem.bffserver.user.service.UserService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;


import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(TradingInfoController.class)
@Import({SecurityConfig.class, JwtAuthenticationEntryPoint.class})
@ActiveProfiles("test")
@DisplayName("[Controller] 화면용 거래 정보 API 테스트")
class TradingInfoControllerTest {

    @Autowired private MockMvc mockMvc;

    @MockitoBean private StockGroupRegistry stockGroupRegistry;
    @MockitoBean private TradingHaltAdminService tradingHaltAdminService;
    @MockitoBean private JwtService jwtService;
    @MockitoBean private TokenRevocationService tokenRevocationService;
    @MockitoBean private UserService userService;
    @MockitoBean private SlackNotifier slackNotifier;

    @Test
    @DisplayName("거래 비용 요율을 돌려준다 (수수료 0.015%, 매도 세금 0.20%, 절사)")
    void costRates() throws Exception {
        mockMvc.perform(get("/api/v1/trading/cost-rates").with(user("u")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.feeRate").value(0.00015))
                .andExpect(jsonPath("$.sellTaxRate").value(0.002))
                .andExpect(jsonPath("$.rounding").value("FLOOR"));
    }

    @Test
    @DisplayName("종목 거래 상태와 모의거래 가능 여부를 돌려준다")
    void status_ok() throws Exception {
        given(stockGroupRegistry.isTradable("005930")).willReturn(true);
        given(tradingHaltAdminService.status("005930")).willReturn(TradingHaltAdminService.TradingStatus.VI);

        mockMvc.perform(get("/api/v1/trading/status/005930").with(user("u")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stockCode").value("005930"))
                .andExpect(jsonPath("$.tradable").value(true))
                .andExpect(jsonPath("$.status").value("VI"));
    }

    @Test
    @DisplayName("종목 코드가 6자리 숫자가 아니면 400, 로그인하지 않으면 401")
    void status_invalid() throws Exception {
        mockMvc.perform(get("/api/v1/trading/status/abc").with(user("u")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/trading/status/005930"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(tradingHaltAdminService);
    }
}
