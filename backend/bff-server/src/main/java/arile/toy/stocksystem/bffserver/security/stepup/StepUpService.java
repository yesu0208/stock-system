package arile.toy.stocksystem.bffserver.security.stepup;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import arile.toy.stocksystem.bffserver.exception.stepup.StepUpPasswordMismatchException;
import arile.toy.stocksystem.bffserver.exception.stepup.StepUpRequiredException;
import arile.toy.stocksystem.bffserver.exception.user.LoginLockedException;
import arile.toy.stocksystem.bffserver.security.service.LoginAttemptService;
import arile.toy.stocksystem.bffserver.security.totp.TotpService;
import arile.toy.stocksystem.bffserver.user.service.UserService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * 추가 인증(step-up): 위험한 작업 직전에 본인 확인을 한 번 더 받고, 짧게 유효한 토큰을 발급
 *  - 2단계 인증을 켠 사용자는 OTP 번호만 받음 (비밀번호로 대신하면 2단계 인증의 의미가 없음, 복구 코드도 받지 않음)
 *  - 안 켠 사용자는 비밀번호, 실패 횟수는 로그인 실패 잠금과 같이 셈 (로그인·추가 인증을 합쳐 10분에 5번)
 *  - 토큰은 auth.step-up.ttl 동안 여러 번 쓸 수 있음 (연달아 하는 관리자 작업마다 다시 묻지 않게)
 *  - 위험한 작업은 require 로 확인: 토큰이 없거나 만료·남의 토큰이면 428
 */
@Service
public class StepUpService {

    public static final String HEADER = "X-Step-Up-Token";

    private final TotpService totpService;
    private final UserService userService;
    private final LoginAttemptService loginAttemptService;
    private final StepUpTokenStore tokenStore;
    private final Duration ttl;

    public StepUpService(TotpService totpService,
                         UserService userService,
                         LoginAttemptService loginAttemptService,
                         StepUpTokenStore tokenStore,
                         @Value("${auth.step-up.ttl:5m}") Duration ttl) {
        this.totpService = totpService;
        this.userService = userService;
        this.loginAttemptService = loginAttemptService;
        this.tokenStore = tokenStore;
        this.ttl = ttl;
    }

    public record Issued(String token, Duration ttl) {
    }

    public StepUpMethod method(String username) {
        return totpService.isEnabled(username) ? StepUpMethod.OTP : StepUpMethod.PASSWORD;
    }

    /**
     * 본인 확인이 맞으면 토큰 발급
     *  - OTP: 틀리면 400, 5번 틀려 잠기면 429 (TotpService)
     *  - 비밀번호: 틀리면 400, 로그인 실패와 합쳐 5번이면 429
     */
    public Issued issue(String username, String code, String password) {
        if (method(username) == StepUpMethod.OTP) {
            if (code == null || code.isBlank()) {
                throw new ClientErrorException(HttpStatus.BAD_REQUEST, "인증 번호를 입력해 주세요.");
            }
            totpService.verifyCode(username, code.trim());
        } else {
            if (password == null || password.isEmpty()) {
                throw new ClientErrorException(HttpStatus.BAD_REQUEST, "비밀번호를 입력해 주세요.");
            }
            verifyPassword(username, password);
        }
        return new Issued(tokenStore.issue(username, ttl), ttl);
    }

    /** 위험한 작업 직전에 호출: 이 사용자의 유효한 토큰이 아니면 428 */
    public void require(String username, String token) {
        if (token == null || token.isBlank()) {
            throw new StepUpRequiredException();
        }
        boolean valid = tokenStore.find(token).map(username::equals).orElse(false);
        if (!valid) {
            throw new StepUpRequiredException();
        }
    }

    private void verifyPassword(String username, String password) {
        try {
            loginAttemptService.checkNotLocked(username);
        } catch (LoginLockedException e) {
            throw new ClientErrorException(HttpStatus.TOO_MANY_REQUESTS, "비밀번호를 5번 이상 틀려\n10분 동안 확인할 수 없습니다.");
        }
        if (!userService.matchesPassword(username, password)) {
            loginAttemptService.recordFailure(username);
            throw new StepUpPasswordMismatchException();
        }
        loginAttemptService.reset(username);
    }
}
