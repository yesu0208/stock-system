package arile.toy.stocksystem.bffserver.security.controller;

import arile.toy.stocksystem.bffserver.exception.stepup.StepUpPasswordMismatchException;
import arile.toy.stocksystem.bffserver.security.config.JwtAuthenticationEntryPoint;
import arile.toy.stocksystem.bffserver.security.config.SecurityConfig;
import arile.toy.stocksystem.bffserver.security.service.JwtService;
import arile.toy.stocksystem.bffserver.security.service.TokenRevocationService;
import arile.toy.stocksystem.bffserver.security.stepup.StepUpMethod;
import arile.toy.stocksystem.bffserver.security.stepup.StepUpService;
import arile.toy.stocksystem.bffserver.user.notifier.SlackNotifier;
import arile.toy.stocksystem.bffserver.user.service.UserService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(StepUpController.class)
@Import({SecurityConfig.class, JwtAuthenticationEntryPoint.class})
@ActiveProfiles("test")
class StepUpControllerTest {

    private static final String URL = "/api/v1/auth/step-up";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean private StepUpService stepUpService;
    @MockitoBean private JwtService jwtService;
    @MockitoBean private TokenRevocationService tokenRevocationService;   // JwtAuthenticationFilter 의존성
    @MockitoBean private UserService userService;
    @MockitoBean private SlackNotifier slackNotifier;

    @Test
    @DisplayName("로그인하지 않으면 401")
    void requiresLogin() throws Exception {
        mockMvc.perform(get(URL)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"123456\"}"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(stepUpService);
    }

    @Test
    @DisplayName("확인 방법을 알려 준다 (화면이 입력 칸을 고름)")
    void method() throws Exception {
        given(stepUpService.method("user1")).willReturn(StepUpMethod.OTP);

        mockMvc.perform(get(URL).with(user("user1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.method").value("OTP"));
    }

    @Test
    @DisplayName("맞으면 토큰과 유효 시간(초), 틀리면 400")
    void stepUp() throws Exception {
        given(stepUpService.issue("user1", "123456", null))
                .willReturn(new StepUpService.Issued("token-1", Duration.ofMinutes(5)));

        mockMvc.perform(post(URL).with(user("user1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"123456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stepUpToken").value("token-1"))
                .andExpect(jsonPath("$.expiresInSeconds").value(300));

        given(stepUpService.issue("user2", null, "wrong")).willThrow(new StepUpPasswordMismatchException());
        mockMvc.perform(post(URL).with(user("user2"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"wrong\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("비밀번호가 맞지 않습니다."));
    }

    @Test
    @DisplayName("비밀번호가 20자를 넘으면 400 (서비스를 부르지 않음)")
    void tooLong() throws Exception {
        mockMvc.perform(post(URL).with(user("user1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"" + "a".repeat(21) + "\"}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(stepUpService);
    }
}
