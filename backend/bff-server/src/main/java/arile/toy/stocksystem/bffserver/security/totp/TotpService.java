package arile.toy.stocksystem.bffserver.security.totp;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import arile.toy.stocksystem.bffserver.exception.totp.TotpCodeMismatchException;
import arile.toy.stocksystem.bffserver.exception.totp.TotpLockedException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.scripting.support.ResourceScriptSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 2단계 인증(TOTP) 등록·확인
 *  - setup   : 새 비밀값을 만들어 꺼진 상태로 저장 → OTP 앱 등록용 키·otpauth 주소
 *  - enable  : OTP 앱의 번호가 맞으면 켜고 복구 코드 10개 발급 (원문은 이때 한 번만 돌려줌)
 *  - disable / regenerateRecoveryCodes : OTP 번호 또는 복구 코드로 확인
 *  - verifyCode           : OTP 번호만 (추가 인증)
 *  - verifyCodeOrRecovery : OTP 번호 또는 복구 코드 (로그인)
 * 확인 규칙
 *  - 같은 번호는 한 번만: 통과한 시간 단계를 totp:last:{user} 에 기록 (Lua 로 비교·기록을 한 번에)
 *  - 5번 틀리면 10분 잠금: totp:fail:{user} (로그인·추가 인증·켜기·끄기가 같은 횟수를 씀)
 *  - 복구 코드는 한 번만: 쓰지 않은 행만 사용 시각을 기록하는 UPDATE 한 문장
 */
@Slf4j
@Service
public class TotpService {

    static final String ISSUER = "StockSystem";
    static final int SECRET_BYTES = 20;
    static final int WINDOW = 1;
    static final String LAST_STEP_PREFIX = "totp:last:";
    static final String FAIL_PREFIX = "totp:fail:";
    static final int MAX_FAILURES = 5;
    static final Duration LOCK_DURATION = Duration.ofMinutes(10);
    // 허용 구간(앞뒤 window)보다 오래된 단계는 어차피 통과하지 못하므로 그만큼만 기록을 남김
    static final Duration LAST_STEP_TTL = Duration.ofSeconds(TotpCodes.PERIOD_SECONDS * (2L * WINDOW + 2));

    static final RedisScript<Long> ACCEPT_STEP_SCRIPT = script("redis/totp-accept-step.lua");
    static final RedisScript<Long> FAILURE_SCRIPT = script("redis/login-failure.lua");

    private final UserTotpRepository userTotpRepository;
    private final RecoveryCodeRepository recoveryCodeRepository;
    private final TotpSecretCipher cipher;
    private final StringRedisTemplate redisTemplate;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public TotpService(UserTotpRepository userTotpRepository,
                       RecoveryCodeRepository recoveryCodeRepository,
                       TotpSecretCipher cipher,
                       StringRedisTemplate redisTemplate,
                       Clock clock) {
        this.userTotpRepository = userTotpRepository;
        this.recoveryCodeRepository = recoveryCodeRepository;
        this.cipher = cipher;
        this.redisTemplate = redisTemplate;
        this.clock = clock;
    }

    public record Status(boolean enabled, long recoveryCodesLeft) {
    }

    public record SetupResult(String secret, String otpauthUri) {
    }

    @Transactional(readOnly = true)
    public Status status(String username) {
        boolean enabled = isEnabled(username);
        return new Status(enabled, enabled ? recoveryCodeRepository.countByUsernameAndUsedAtIsNull(username) : 0);
    }

    @Transactional(readOnly = true)
    public boolean isEnabled(String username) {
        return userTotpRepository.findById(username).map(UserTotpEntity::isEnabled).orElse(false);
    }

    @Transactional
    public SetupResult setup(String username) {
        byte[] secret = new byte[SECRET_BYTES];
        random.nextBytes(secret);
        String secretCipher = cipher.encrypt(username, secret);
        Instant now = clock.instant();

        UserTotpEntity entity = userTotpRepository.findById(username)
                .map(existing -> {
                    if (existing.isEnabled()) {
                        throw new ClientErrorException(HttpStatus.CONFLICT, "이미 2단계 인증을 쓰고 있습니다. 끈 뒤 다시 등록해 주세요.");
                    }
                    existing.replaceSecret(secretCipher, now);
                    return existing;
                })
                .orElseGet(() -> UserTotpEntity.pending(username, secretCipher, now));
        userTotpRepository.save(entity);

        String base32 = Base32.encode(secret);
        String label = URLEncoder.encode(ISSUER + ":" + username, StandardCharsets.UTF_8).replace("+", "%20");
        String uri = "otpauth://totp/" + label + "?secret=" + base32 + "&issuer=" + ISSUER
                + "&algorithm=SHA1&digits=" + TotpCodes.DIGITS + "&period=" + TotpCodes.PERIOD_SECONDS;
        return new SetupResult(base32, uri);
    }

    /** @return 새 복구 코드 (원문은 지금 한 번만 돌려줌) */
    @Transactional
    public List<String> enable(String username, String code) {
        UserTotpEntity entity = userTotpRepository.findById(username)
                .orElseThrow(() -> new ClientErrorException(HttpStatus.BAD_REQUEST, "먼저 2단계 인증 등록을 시작해 주세요."));
        if (entity.isEnabled()) {
            throw new ClientErrorException(HttpStatus.CONFLICT, "이미 2단계 인증을 쓰고 있습니다.");
        }
        checkNotLocked(username);
        if (!acceptOtp(username, entity, code)) {
            fail(username);
        }
        clearFailures(username);

        entity.enable(clock.instant());
        userTotpRepository.save(entity);
        return issueRecoveryCodes(username);
    }

    @Transactional
    public void disable(String username, String codeOrRecovery) {
        UserTotpEntity entity = requireEnabled(username);
        verify(username, entity, codeOrRecovery, true);
        recoveryCodeRepository.deleteByUsername(username);
        userTotpRepository.delete(entity);
    }

    /** 기존 복구 코드는 남은 것까지 모두 무효가 됨 */
    @Transactional
    public List<String> regenerateRecoveryCodes(String username, String codeOrRecovery) {
        UserTotpEntity entity = requireEnabled(username);
        verify(username, entity, codeOrRecovery, true);
        return issueRecoveryCodes(username);
    }

    /**
     * 관리자 해제: 휴대폰과 복구 코드를 모두 잃은 사용자의 비밀값·복구 코드·실패 기록을 지움 (등록 중이던 것도 지움)
     * @return 해제 전에 2단계 인증이 켜져 있었는지
     */
    @Transactional
    public boolean reset(String username) {
        boolean wasEnabled = isEnabled(username);
        recoveryCodeRepository.deleteByUsername(username);
        userTotpRepository.findById(username).ifPresent(userTotpRepository::delete);
        redisTemplate.delete(List.of(FAIL_PREFIX + username, LAST_STEP_PREFIX + username));
        return wasEnabled;
    }

    /** OTP 번호만 확인 (추가 인증). 틀리면 TotpCodeMismatchException, 잠겼으면 TotpLockedException */
    @Transactional(readOnly = true)
    public void verifyCode(String username, String code) {
        verify(username, requireEnabled(username), code, false);
    }

    /** OTP 번호 또는 복구 코드 확인 (로그인). 복구 코드는 맞으면 사용 처리 */
    @Transactional
    public void verifyCodeOrRecovery(String username, String codeOrRecovery) {
        verify(username, requireEnabled(username), codeOrRecovery, true);
    }

    private UserTotpEntity requireEnabled(String username) {
        return userTotpRepository.findById(username)
                .filter(UserTotpEntity::isEnabled)
                .orElseThrow(() -> new ClientErrorException(HttpStatus.BAD_REQUEST, "2단계 인증을 쓰고 있지 않습니다."));
    }

    private void verify(String username, UserTotpEntity entity, String input, boolean allowRecoveryCode) {
        checkNotLocked(username);
        boolean ok = isOtpFormat(input)
                ? acceptOtp(username, entity, input)
                : allowRecoveryCode && useRecoveryCode(username, input);
        if (!ok) {
            fail(username);
        }
        clearFailures(username);
    }

    private static boolean isOtpFormat(String input) {
        return input != null && input.matches("\\d{" + TotpCodes.DIGITS + "}");
    }

    private boolean acceptOtp(String username, UserTotpEntity entity, String code) {
        byte[] secret;
        try {
            secret = cipher.decrypt(username, entity.getSecretCipher());
        } catch (IllegalStateException e) {
            // 키가 바뀌었거나 값이 손상됨: OTP 로는 확인할 수 없음 (복구 코드는 해시라 키와 무관하게 쓸 수 있음)
            log.error("TOTP secret could not be decrypted. username={}", username);
            return false;
        }
        long step = TotpCodes.matchingStep(secret, code, clock.instant().getEpochSecond(), WINDOW);
        if (step < 0) {
            return false;
        }
        Long accepted = redisTemplate.execute(ACCEPT_STEP_SCRIPT, List.of(LAST_STEP_PREFIX + username),
                Long.toString(step), Long.toString(LAST_STEP_TTL.toMillis()));
        return accepted != null && accepted == 1L;
    }

    private boolean useRecoveryCode(String username, String input) {
        String normalized = RecoveryCodes.normalize(input);
        if (normalized == null) {
            return false;
        }
        boolean used = recoveryCodeRepository.markUsed(username, RecoveryCodes.hash(normalized), clock.instant()) == 1;
        if (used) {
            log.info("TOTP recovery code used. username={}", username);
        }
        return used;
    }

    private List<String> issueRecoveryCodes(String username) {
        recoveryCodeRepository.deleteByUsername(username);
        Instant now = clock.instant();
        List<String> codes = RecoveryCodes.generate();
        recoveryCodeRepository.saveAll(codes.stream()
                .map(code -> RecoveryCodeEntity.of(username, RecoveryCodes.hash(RecoveryCodes.normalize(code)), now))
                .toList());
        return codes;
    }

    private void checkNotLocked(String username) {
        String failures = redisTemplate.opsForValue().get(FAIL_PREFIX + username);
        if (failures != null && Long.parseLong(failures) >= MAX_FAILURES) {
            throw new TotpLockedException();
        }
    }

    private void fail(String username) {
        redisTemplate.execute(FAILURE_SCRIPT, List.of(FAIL_PREFIX + username),
                String.valueOf(LOCK_DURATION.toMillis()), String.valueOf(MAX_FAILURES));
        throw new TotpCodeMismatchException();
    }

    private void clearFailures(String username) {
        redisTemplate.delete(FAIL_PREFIX + username);
    }

    private static RedisScript<Long> script(String path) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setScriptSource(new ResourceScriptSource(new ClassPathResource(path)));
        script.setResultType(Long.class);
        return script;
    }
}
