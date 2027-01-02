package arile.toy.stocksystem.bffserver.admin.controller;

import arile.toy.stocksystem.bffserver.exception.stepup.StepUpRequiredException;
import arile.toy.stocksystem.bffserver.security.config.JwtAuthenticationEntryPoint;
import arile.toy.stocksystem.bffserver.security.config.SecurityConfig;
import arile.toy.stocksystem.bffserver.security.service.JwtService;
import arile.toy.stocksystem.bffserver.security.service.TokenRevocationService;
import arile.toy.stocksystem.bffserver.security.stepup.StepUpService;
import arile.toy.stocksystem.bffserver.security.totp.TotpService;
import arile.toy.stocksystem.bffserver.security.totp.TotpService.Status;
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

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AdminTotpController.class)
@Import({SecurityConfig.class, JwtAuthenticationEntryPoint.class})
@ActiveProfiles("test")
class AdminTotpControllerTest {

    private static final String URL = "/api/v1/admin/users/user7/totp-reset";
    private static final String STATUS_URL = "/api/v1/admin/users/user7/totp";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean private TotpService totpService;
    @MockitoBean private UserService userService;
    @MockitoBean private StepUpService stepUpService;   // 관리자 쓰기 작업의 추가 인증 (StepUpInterceptor)
    @MockitoBean private JwtService jwtService;
    @MockitoBean private TokenRevocationService tokenRevocationService;   // JwtAuthenticationFilter 의존성
    @MockitoBean private SlackNotifier slackNotifier;

    @Test
    @DisplayName("관리자가 해제하면 비밀값·복구 코드를 지우고 그 사용자의 세션을 모두 끊는다 (204)")
    void reset() throws Exception {
        given(totpService.reset("user7")).willReturn(true);

        mockMvc.perform(post(URL).with(user("admin").roles("ADMIN")).header("X-Step-Up-Token", "token-1"))
                .andExpect(status().isNoContent());

        verify(stepUpService).require("admin", "token-1");
        verify(userService).revokeAllSessions("user7", "admin totp reset");
    }

    @Test
    @DisplayName("2단계 인증을 쓰지 않는 사용자면 409 이고 세션은 끊지 않는다")
    void notEnabled() throws Exception {
        given(totpService.reset("user7")).willReturn(false);

        mockMvc.perform(post(URL).with(user("admin").roles("ADMIN")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("이 사용자는 2단계 인증을 쓰고 있지 않습니다."));

        verify(userService, never()).revokeAllSessions(anyString(), anyString());
    }

    @Test
    @DisplayName("관리자 본인의 추가 인증이 없으면 428 로 해제하지 않는다")
    void requiresStepUp() throws Exception {
        willThrow(new StepUpRequiredException()).given(stepUpService).require("admin", null);

        mockMvc.perform(post(URL).with(user("admin").roles("ADMIN")))
                .andExpect(status().isPreconditionRequired());

        verifyNoInteractions(totpService);
    }

    @Test
    @DisplayName("일반 사용자는 403")
    void forbidden() throws Exception {
        mockMvc.perform(post(URL).with(user("user1").roles("USER")))
                .andExpect(status().isForbidden());

        verifyNoInteractions(totpService);
    }

    @Test
    @DisplayName("관리자는 사용자의 2단계 인증 사용 여부와 남은 복구 코드 수를 본다 (조회라 추가 인증 없음)")
    void totpStatus() throws Exception {
        given(totpService.status("user7")).willReturn(new Status(true, 3));

        mockMvc.perform(get(STATUS_URL).with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.recoveryCodesLeft").value(3));

        verifyNoInteractions(stepUpService);
    }

    @Test
    @DisplayName("일반 사용자는 다른 사용자의 2단계 인증 상태를 볼 수 없다 (403)")
    void totpStatus_forbidden() throws Exception {
        mockMvc.perform(get(STATUS_URL).with(user("user1").roles("USER")))
                .andExpect(status().isForbidden());

        verifyNoInteractions(totpService);
    }
}
