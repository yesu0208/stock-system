package arile.toy.stocksystem.bffserver.security.controller;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import arile.toy.stocksystem.bffserver.exception.stepup.StepUpRequiredException;
import arile.toy.stocksystem.bffserver.exception.totp.TotpCodeMismatchException;
import arile.toy.stocksystem.bffserver.exception.totp.TotpLockedException;
import arile.toy.stocksystem.bffserver.security.config.JwtAuthenticationEntryPoint;
import arile.toy.stocksystem.bffserver.security.config.SecurityConfig;
import arile.toy.stocksystem.bffserver.security.service.JwtService;
import arile.toy.stocksystem.bffserver.security.service.TokenRevocationService;
import arile.toy.stocksystem.bffserver.security.totp.TotpService;
import arile.toy.stocksystem.bffserver.user.notifier.SlackNotifier;
import arile.toy.stocksystem.bffserver.user.service.UserService;
import arile.toy.stocksystem.bffserver.security.stepup.StepUpService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(TotpController.class)
@Import({SecurityConfig.class, JwtAuthenticationEntryPoint.class})
@ActiveProfiles("test")
class TotpControllerTest {

    private static final String BASE = "/api/v1/auth/totp";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean private TotpService totpService;
    @MockitoBean private StepUpService stepUpService;   // 위험한 작업의 추가 인증 (StepUpInterceptor)
    @MockitoBean private JwtService jwtService;
    @MockitoBean private TokenRevocationService tokenRevocationService;   // JwtAuthenticationFilter 의존성
    @MockitoBean private UserService userService;
    @MockitoBean private SlackNotifier slackNotifier;

    private static final String CODE_BODY = "{\"code\":\"123456\"}";

    @Test
    @DisplayName("로그인하지 않으면 401 (설정 API 전부)")
    void requiresLogin() throws Exception {
        mockMvc.perform(get(BASE)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(BASE + "/setup")).andExpect(status().isUnauthorized());
        mockMvc.perform(post(BASE + "/enable").contentType(MediaType.APPLICATION_JSON).content(CODE_BODY))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(BASE + "/disable").contentType(MediaType.APPLICATION_JSON).content(CODE_BODY))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(totpService);
    }

    @Test
    @DisplayName("상태: 켜짐 여부와 남은 복구 코드 개수")
    void status_() throws Exception {
        given(totpService.status("user1")).willReturn(new TotpService.Status(true, 7));

        mockMvc.perform(get(BASE).with(user("user1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.recoveryCodesLeft").value(7));
    }

    @Test
    @DisplayName("등록 시작: 키와 otpauth 주소를 돌려준다, 이미 켜져 있으면 409")
    void setup() throws Exception {
        given(totpService.setup("user1"))
                .willReturn(new TotpService.SetupResult("JBSWY3DPEHPK3PXP", "otpauth://totp/StockSystem%3Auser1?secret=JBSWY3DPEHPK3PXP"));

        mockMvc.perform(post(BASE + "/setup").with(user("user1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.secret").value("JBSWY3DPEHPK3PXP"))
                .andExpect(jsonPath("$.otpauthUri").value("otpauth://totp/StockSystem%3Auser1?secret=JBSWY3DPEHPK3PXP"));

        given(totpService.setup("user2")).willThrow(new ClientErrorException(HttpStatus.CONFLICT, "이미 2단계 인증을 쓰고 있습니다."));
        mockMvc.perform(post(BASE + "/setup").with(user("user2")))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("등록 시작은 추가 인증이 필요하다 (토큰만 훔친 사람이 자기 OTP 앱으로 켜지 못하게), 없으면 428")
    void setupRequiresStepUp() throws Exception {
        willThrow(new StepUpRequiredException()).given(stepUpService).require("user1", null);

        mockMvc.perform(post(BASE + "/setup").with(user("user1")))
                .andExpect(status().isPreconditionRequired());

        verifyNoInteractions(totpService);
    }

    @Test
    @DisplayName("켜기: 번호가 맞으면 복구 코드 10개, 틀리면 400, 잠겼으면 429")
    void enable() throws Exception {
        List<String> codes = List.of("AAAA-BBBB-CC", "DDDD-EEEE-FF");
        given(totpService.enable("user1", "123456")).willReturn(codes);

        mockMvc.perform(post(BASE + "/enable").with(user("user1"))
                        .contentType(MediaType.APPLICATION_JSON).content(CODE_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recoveryCodes[0]").value("AAAA-BBBB-CC"))
                .andExpect(jsonPath("$.recoveryCodes.length()").value(2));

        given(totpService.enable("user2", "123456")).willThrow(new TotpCodeMismatchException());
        mockMvc.perform(post(BASE + "/enable").with(user("user2"))
                        .contentType(MediaType.APPLICATION_JSON).content(CODE_BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("인증 번호가 맞지 않습니다."));

        given(totpService.enable("user3", "123456")).willThrow(new TotpLockedException());
        mockMvc.perform(post(BASE + "/enable").with(user("user3"))
                        .contentType(MediaType.APPLICATION_JSON).content(CODE_BODY))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.message").value("인증 번호를 5번 이상 틀려\n10분 동안 확인할 수 없습니다."));
    }

    @Test
    @DisplayName("번호가 비어 있거나 너무 길면 400 (서비스를 부르지 않음)")
    void invalidBody() throws Exception {
        mockMvc.perform(post(BASE + "/enable").with(user("user1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post(BASE + "/disable").with(user("user1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + "1".repeat(21) + "\"}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(totpService);
    }

    @Test
    @DisplayName("끄기: 204, 복구 코드 재발급: 새 코드")
    void disableAndRegenerate() throws Exception {
        mockMvc.perform(post(BASE + "/disable").with(user("user1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"ABCD-EFGH-JK\"}"))
                .andExpect(status().isNoContent());
        verify(totpService).disable("user1", "ABCD-EFGH-JK");

        given(totpService.regenerateRecoveryCodes("user1", "123456")).willReturn(List.of("AAAA-BBBB-CC"));
        mockMvc.perform(post(BASE + "/recovery-codes").with(user("user1"))
                        .contentType(MediaType.APPLICATION_JSON).content(CODE_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recoveryCodes[0]").value("AAAA-BBBB-CC"));

        willThrow(new TotpCodeMismatchException()).given(totpService).disable(anyString(), anyString());
        mockMvc.perform(post(BASE + "/disable").with(user("user2"))
                        .contentType(MediaType.APPLICATION_JSON).content(CODE_BODY))
                .andExpect(status().isBadRequest());
    }
}
