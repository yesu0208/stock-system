package arile.toy.stocksystem.bffserver.market.halt;

import arile.toy.stocksystem.bffserver.security.config.JwtAuthenticationEntryPoint;
import arile.toy.stocksystem.bffserver.security.config.SecurityConfig;
import arile.toy.stocksystem.bffserver.security.service.JwtService;
import arile.toy.stocksystem.bffserver.security.service.TokenRevocationService;
import arile.toy.stocksystem.bffserver.user.notifier.SlackNotifier;
import arile.toy.stocksystem.bffserver.user.service.UserService;
import arile.toy.stocksystem.bffserver.security.stepup.StepUpService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(TradingHaltAdminController.class)
@Import({SecurityConfig.class, JwtAuthenticationEntryPoint.class})
@ActiveProfiles("test")
@DisplayName("[Controller] 관리자 긴급 주문 차단 API 테스트")
class TradingHaltAdminControllerTest {

    @Autowired private MockMvc mockMvc;

    @MockitoBean private TradingHaltAdminService tradingHaltAdminService;
    @MockitoBean private StepUpService stepUpService;   // 위험한 작업의 추가 인증 (StepUpInterceptor)
    @MockitoBean private JwtService jwtService;
    @MockitoBean private TokenRevocationService tokenRevocationService;
    @MockitoBean private UserService userService;
    @MockitoBean private SlackNotifier slackNotifier;

    @Test
    @DisplayName("관리자는 전체·종목 차단을 켜고 끌 수 있다")
    void admin_setHalted() throws Exception {
        mockMvc.perform(put("/api/v1/admin/trading-halt").param("halted", "true")
                        .with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stockCode").value("ALL"))
                .andExpect(jsonPath("$.halted").value(true));
        mockMvc.perform(put("/api/v1/admin/trading-halt").param("stockCode", "005930").param("halted", "false")
                        .with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stockCode").value("005930"));

        verify(tradingHaltAdminService).setHalted(null, true);
        verify(tradingHaltAdminService).setHalted("005930", false);
    }

    @Test
    @DisplayName("관리자가 아니면 403, 종목 코드가 잘못되면 400")
    void nonAdminOrInvalid() throws Exception {
        mockMvc.perform(put("/api/v1/admin/trading-halt").param("halted", "true")
                        .with(user("u").roles("USER")).with(csrf()))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/v1/admin/trading-halt").param("stockCode", "12").param("halted", "true")
                        .with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(tradingHaltAdminService);
    }

    @Test
    @DisplayName("현재 차단 상태를 조회한다")
    void get_status() throws Exception {
        given(tradingHaltAdminService.isAllHalted()).willReturn(true);
        given(tradingHaltAdminService.status("005930")).willReturn(TradingHaltAdminService.TradingStatus.HALTED);

        mockMvc.perform(get("/api/v1/admin/trading-halt").with(user("admin").roles("ADMIN")))
                .andExpect(jsonPath("$.halted").value(true));
        mockMvc.perform(get("/api/v1/admin/trading-halt").param("stockCode", "005930").with(user("admin").roles("ADMIN")))
                .andExpect(jsonPath("$.status").value("HALTED"));
    }
}
