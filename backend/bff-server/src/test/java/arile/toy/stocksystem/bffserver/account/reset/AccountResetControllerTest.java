package arile.toy.stocksystem.bffserver.account.reset;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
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
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AccountResetController.class)
@Import({SecurityConfig.class, JwtAuthenticationEntryPoint.class})
@ActiveProfiles("test")
@DisplayName("[Controller] 계좌 초기화 API 테스트")
class AccountResetControllerTest {

    @Autowired private MockMvc mockMvc;

    @MockitoBean private AccountResetService accountResetService;
    @MockitoBean private JwtService jwtService;
    @MockitoBean private TokenRevocationService tokenRevocationService;
    @MockitoBean private UserService userService;
    @MockitoBean private SlackNotifier slackNotifier;

    @Test
    @DisplayName("본인 계좌를 초기화한다 (로그인 필요)")
    void resetMine() throws Exception {
        mockMvc.perform(post("/api/v1/account/reset").with(user("u1")))
                .andExpect(status().isOk());
        verify(accountResetService).reset("u1");

        mockMvc.perform(post("/api/v1/account/reset")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("조건이 안 맞으면 서비스가 준 상태·이유를 그대로 돌려준다")
    void conflict() throws Exception {
        willThrow(new ClientErrorException(HttpStatus.CONFLICT, "미체결 주문이 남아 있습니다."))
                .given(accountResetService).reset("u1");

        mockMvc.perform(post("/api/v1/account/reset").with(user("u1")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("미체결 주문이 남아 있습니다."));
    }

    @Test
    @DisplayName("관리자는 다른 사용자 계좌를 초기화할 수 있고, 일반 사용자는 403")
    void admin() throws Exception {
        mockMvc.perform(post("/api/v1/admin/users/u2/account-reset").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk());
        verify(accountResetService).reset("u2");

        mockMvc.perform(post("/api/v1/admin/users/u3/account-reset").with(user("u1").roles("USER")))
                .andExpect(status().isForbidden());
    }
}
