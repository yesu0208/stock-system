package arile.toy.stocksystem.bffserver.security.stepup;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import arile.toy.stocksystem.bffserver.exception.stepup.StepUpPasswordMismatchException;
import arile.toy.stocksystem.bffserver.exception.stepup.StepUpRequiredException;
import arile.toy.stocksystem.bffserver.exception.totp.TotpCodeMismatchException;
import arile.toy.stocksystem.bffserver.exception.user.LoginLockedException;
import arile.toy.stocksystem.bffserver.security.service.LoginAttemptService;
import arile.toy.stocksystem.bffserver.security.totp.TotpService;
import arile.toy.stocksystem.bffserver.user.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class StepUpServiceTest {

    private static final String USER = "user1";
    private static final Duration TTL = Duration.ofMinutes(5);

    private TotpService totpService;
    private UserService userService;
    private LoginAttemptService loginAttemptService;
    private StepUpTokenStore tokenStore;
    private StepUpService service;

    @BeforeEach
    void setUp() {
        totpService = mock(TotpService.class);
        userService = mock(UserService.class);
        loginAttemptService = mock(LoginAttemptService.class);
        tokenStore = mock(StepUpTokenStore.class);
        service = new StepUpService(totpService, userService, loginAttemptService, tokenStore, TTL);
        given(tokenStore.issue(USER, TTL)).willReturn("token-1");
    }

    @Test
    @DisplayName("확인 방법: 2단계 인증을 켰으면 OTP, 아니면 비밀번호")
    void method() {
        given(totpService.isEnabled(USER)).willReturn(true);
        assertThat(service.method(USER)).isEqualTo(StepUpMethod.OTP);

        given(totpService.isEnabled(USER)).willReturn(false);
        assertThat(service.method(USER)).isEqualTo(StepUpMethod.PASSWORD);
    }

    @Nested
    @DisplayName("2단계 인증 사용자 (OTP)")
    class Otp {

        @BeforeEach
        void enabled() {
            given(totpService.isEnabled(USER)).willReturn(true);
        }

        @Test
        @DisplayName("OTP 번호가 맞으면 설정한 유효 시간(5분)의 토큰을 발급한다")
        void issue() {
            StepUpService.Issued issued = service.issue(USER, " 123456 ", null);

            assertThat(issued.token()).isEqualTo("token-1");
            assertThat(issued.ttl()).isEqualTo(TTL);
            verify(totpService).verifyCode(USER, "123456");
        }

        @Test
        @DisplayName("비밀번호로는 대신할 수 없다 (번호가 없으면 400, 비밀번호는 확인하지 않음)")
        void passwordNotAccepted() {
            assertThatThrownBy(() -> service.issue(USER, null, "password1!"))
                    .isInstanceOf(ClientErrorException.class)
                    .extracting("status").isEqualTo(HttpStatus.BAD_REQUEST);

            verify(userService, never()).matchesPassword(anyString(), anyString());
            verify(tokenStore, never()).issue(anyString(), any());
        }

        @Test
        @DisplayName("번호가 틀리면 TotpService 의 400 을 그대로 던지고 토큰을 발급하지 않는다")
        void wrongCode() {
            willThrow(new TotpCodeMismatchException()).given(totpService).verifyCode(USER, "000000");

            assertThatThrownBy(() -> service.issue(USER, "000000", null)).isInstanceOf(TotpCodeMismatchException.class);
            verify(tokenStore, never()).issue(anyString(), any());
        }
    }

    @Nested
    @DisplayName("2단계 인증을 안 쓰는 사용자 (비밀번호)")
    class Password {

        @Test
        @DisplayName("비밀번호가 맞으면 토큰을 발급하고 로그인 실패 기록을 지운다")
        void issue() {
            given(userService.matchesPassword(USER, "password1!")).willReturn(true);

            assertThat(service.issue(USER, null, "password1!").token()).isEqualTo("token-1");
            verify(loginAttemptService).checkNotLocked(USER);
            verify(loginAttemptService).reset(USER);
        }

        @Test
        @DisplayName("틀리면 400 을 던지고 로그인 실패와 같이 센다")
        void wrongPassword() {
            given(userService.matchesPassword(USER, "wrong")).willReturn(false);

            assertThatThrownBy(() -> service.issue(USER, null, "wrong")).isInstanceOf(StepUpPasswordMismatchException.class);
            verify(loginAttemptService).recordFailure(USER);
            verify(tokenStore, never()).issue(anyString(), any());
        }

        @Test
        @DisplayName("로그인 실패와 합쳐 5번이면 비밀번호를 확인하지 않고 429")
        void locked() {
            willThrow(new LoginLockedException()).given(loginAttemptService).checkNotLocked(USER);

            assertThatThrownBy(() -> service.issue(USER, null, "password1!"))
                    .isInstanceOf(ClientErrorException.class)
                    .extracting("status").isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            verify(userService, never()).matchesPassword(anyString(), anyString());
        }

        @Test
        @DisplayName("비밀번호가 비어 있으면 400")
        void emptyPassword() {
            assertThatThrownBy(() -> service.issue(USER, "123456", ""))
                    .isInstanceOf(ClientErrorException.class)
                    .extracting("status").isEqualTo(HttpStatus.BAD_REQUEST);
        }
    }

    @Nested
    @DisplayName("토큰 확인 (require)")
    class Require {

        @Test
        @DisplayName("이 사용자의 유효한 토큰이면 통과")
        void valid() {
            given(tokenStore.find("token-1")).willReturn(Optional.of(USER));

            assertThatCode(() -> service.require(USER, "token-1")).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("토큰이 없거나 만료됐거나 남의 토큰이면 428")
        void invalid() {
            given(tokenStore.find("expired")).willReturn(Optional.empty());
            given(tokenStore.find("someone-elses")).willReturn(Optional.of("user2"));

            assertThatThrownBy(() -> service.require(USER, null)).isInstanceOf(StepUpRequiredException.class);
            assertThatThrownBy(() -> service.require(USER, " ")).isInstanceOf(StepUpRequiredException.class);
            assertThatThrownBy(() -> service.require(USER, "expired")).isInstanceOf(StepUpRequiredException.class);
            assertThatThrownBy(() -> service.require(USER, "someone-elses"))
                    .isInstanceOf(StepUpRequiredException.class)
                    .extracting("status").isEqualTo(HttpStatus.PRECONDITION_REQUIRED);
        }
    }
}
