package arile.toy.stocksystem.bffserver.security.totp;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;

/**
 * 로그인 OTP 확인표: 비밀번호는 맞았고 OTP 번호를 기다리는 로그인 (Redis login:otp:{확인표} = 사용자, 5분)
 *  - 비밀번호를 다시 보내지 않고, 아이디만으로 OTP 를 맞히는 공격도 막기 위해 '비밀번호를 통과했다'는 표시로 씀
 *  - 확인표는 추측할 수 없는 무작위 값 (32바이트), 로그인이 끝나거나 잠기면 지움
 */
@Component
@RequiredArgsConstructor
public class LoginOtpTicketStore {

    static final String PREFIX = "login:otp:";
    static final Duration TTL = Duration.ofMinutes(5);
    private static final int TICKET_BYTES = 32;

    private final StringRedisTemplate redisTemplate;
    private final SecureRandom random = new SecureRandom();

    public String issue(String username) {
        byte[] bytes = new byte[TICKET_BYTES];
        random.nextBytes(bytes);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        redisTemplate.opsForValue().set(PREFIX + ticket, username, TTL);
        return ticket;
    }

    /** 확인표의 사용자 (없거나 만료됐으면 빈 값) */
    public Optional<String> find(String ticket) {
        return Optional.ofNullable(redisTemplate.opsForValue().get(PREFIX + ticket));
    }

    public void delete(String ticket) {
        redisTemplate.delete(PREFIX + ticket);
    }
}
