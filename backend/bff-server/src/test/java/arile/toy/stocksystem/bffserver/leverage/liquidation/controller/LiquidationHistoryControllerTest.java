package arile.toy.stocksystem.bffserver.leverage.liquidation.controller;

import arile.toy.stocksystem.bffserver.admin.service.AdminAccessService;
import arile.toy.stocksystem.bffserver.exception.admin.AdminAccessDeniedException;
import arile.toy.stocksystem.bffserver.leverage.liquidation.client.LiquidationHistoryApiClient;
import arile.toy.stocksystem.bffserver.leverage.liquidation.dto.LiquidationHistoryItem;
import arile.toy.stocksystem.bffserver.leverage.liquidation.dto.LiquidationHistoryResponse;
import arile.toy.stocksystem.bffserver.security.config.JwtAuthenticationEntryPoint;
import arile.toy.stocksystem.bffserver.security.config.SecurityConfig;
import arile.toy.stocksystem.bffserver.security.service.JwtService;
import arile.toy.stocksystem.bffserver.security.service.TokenRevocationService;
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

import java.time.Instant;
import java.util.List;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(LiquidationHistoryController.class)
@Import({SecurityConfig.class, JwtAuthenticationEntryPoint.class, AdminAccessService.class})
@ActiveProfiles("test")
class LiquidationHistoryControllerTest {

    private static final String URL = "/api/v1/users/liquidations";
    private static final LiquidationHistoryResponse RESPONSE = new LiquidationHistoryResponse(List.of(), true);

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean private LiquidationHistoryApiClient liquidationHistoryApiClient;
    @MockitoBean private JwtService jwtService;
    @MockitoBean private TokenRevocationService tokenRevocationService;   // JwtAuthenticationFilter 의존성
    @MockitoBean private UserService userService;
    @MockitoBean private SlackNotifier slackNotifier;

    @Test
    @DisplayName("본인 내역: 로그인 사용자 기준으로 페이지를 넘겨 조회한다")
    void ownHistory() throws Exception {
        given(liquidationHistoryApiClient.getHistory("user1", 1, 20)).willReturn(RESPONSE);

        mockMvc.perform(get(URL).with(user("user1")).param("page", "1").param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasNext").value(true));
    }

    @Test
    @DisplayName("청산 내역 항목을 그대로 돌려주고, 청산 시각은 ISO 문자열로 내보낸다")
    void responseShape() throws Exception {
        given(liquidationHistoryApiClient.getHistory("user1", 0, 20)).willReturn(new LiquidationHistoryResponse(
                List.of(new LiquidationHistoryItem(7L, "005930", "X2", 10, 48_000L, 480_000L, 500_000L, 20_000L,
                        Instant.parse("2026-12-30T11:10:00Z"))), false));

        mockMvc.perform(get(URL).with(user("user1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].stockCode").value("005930"))
                .andExpect(jsonPath("$.items[0].leverageRatio").value("X2"))
                .andExpect(jsonPath("$.items[0].liquidatedQuantity").value(10))
                .andExpect(jsonPath("$.items[0].settlementPrice").value(48_000))
                .andExpect(jsonPath("$.items[0].repaidLoanAmount").value(500_000))
                .andExpect(jsonPath("$.items[0].shortfall").value(20_000))
                .andExpect(jsonPath("$.items[0].liquidatedAt").value("2026-12-30T11:10:00Z"))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    @DisplayName("페이지·개수를 생략하면 0페이지·20개로 조회한다")
    void defaultPaging() throws Exception {
        given(liquidationHistoryApiClient.getHistory("user1", 0, 20)).willReturn(RESPONSE);

        mockMvc.perform(get(URL).with(user("user1")))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("로그인하지 않으면 401을 반환하고 내부 서버를 호출하지 않는다")
    void anonymous_401() throws Exception {
        mockMvc.perform(get(URL))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(liquidationHistoryApiClient);
    }

    @Test
    @DisplayName("일반 사용자가 다른 사람의 내역을 요청하면 거부하고 내부 서버를 호출하지 않는다")
    void otherUser_denied() throws Exception {
        mockMvc.perform(get(URL).param("username", "victim").with(user("user1")))
                .andExpect(status().is(new AdminAccessDeniedException().getStatus().value()));

        verifyNoInteractions(liquidationHistoryApiClient);
    }

    @Test
    @DisplayName("관리자는 username으로 다른 사용자의 내역을 조회한다")
    void adminViewsOtherUser() throws Exception {
        given(liquidationHistoryApiClient.getHistory("user1", 0, 20)).willReturn(RESPONSE);

        mockMvc.perform(get(URL).param("username", "user1").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("내부 서버 호출이 실패하면(null) 500을 반환한다")
    void clientFails_500() throws Exception {
        given(liquidationHistoryApiClient.getHistory("user1", 0, 20)).willReturn(null);

        mockMvc.perform(get(URL).with(user("user1")))
                .andExpect(status().isInternalServerError());
    }
}
