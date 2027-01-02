package arile.toy.stocksystem.bffserver.security.totp;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import arile.toy.stocksystem.bffserver.exception.totp.TotpCodeMismatchException;
import arile.toy.stocksystem.bffserver.exception.totp.TotpLockedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class TotpServiceTest {

    private static final String USER = "user1";
    private static final Instant NOW = Instant.parse("2027-01-02T09:00:15Z");
    private static final long STEP = TotpCodes.step(NOW.getEpochSecond());
    private static final byte[] SECRET = "12345678901234567890".getBytes();

    private UserTotpRepository userTotpRepository;
    private RecoveryCodeRepository recoveryCodeRepository;
    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOps;
    private TotpSecretCipher cipher;
    private TotpService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        userTotpRepository = mock(UserTotpRepository.class);
        recoveryCodeRepository = mock(RecoveryCodeRepository.class);
        redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        doReturn(valueOps).when(redisTemplate).opsForValue();
        cipher = new TotpSecretCipher(Base64.getEncoder().encodeToString(new byte[32]), true, "jwt");
        service = new TotpService(userTotpRepository, recoveryCodeRepository, cipher, redisTemplate,
                Clock.fixed(NOW, ZoneOffset.UTC));
        givenStepAccepted(true);
    }

    private UserTotpEntity givenTotp(boolean enabled) {
        UserTotpEntity entity = UserTotpEntity.pending(USER, cipher.encrypt(USER, SECRET), NOW.minusSeconds(60));
        if (enabled) {
            entity.enable(NOW.minusSeconds(30));
        }
        given(userTotpRepository.findById(USER)).willReturn(Optional.of(entity));
        return entity;
    }

    private void givenStepAccepted(boolean accepted) {
        given(redisTemplate.execute(eq(TotpService.ACCEPT_STEP_SCRIPT), anyList(), anyString(), anyString()))
                .willReturn(accepted ? 1L : 0L);
    }

    private static String currentCode() {
        return TotpCodes.code(SECRET, NOW.getEpochSecond());
    }

    private void verifyFailureRecorded() {
        verify(redisTemplate).execute(eq(TotpService.FAILURE_SCRIPT), eq(List.of("totp:fail:" + USER)), anyString(), anyString());
    }

    @Nested
    @DisplayName("등록 시작 (setup)")
    class Setup {

        @Test
        @DisplayName("처음이면 꺼진 상태로 암호화한 비밀값을 저장하고, 32글자 키와 otpauth 주소를 돌려준다")
        void firstSetup() {
            given(userTotpRepository.findById(USER)).willReturn(Optional.empty());

            TotpService.SetupResult result = service.setup(USER);

            ArgumentCaptor<UserTotpEntity> saved = ArgumentCaptor.forClass(UserTotpEntity.class);
            verify(userTotpRepository).save(saved.capture());
            assertThat(saved.getValue().isEnabled()).isFalse();
            assertThat(saved.getValue().getSecretCipher()).startsWith("v1:");
            assertThat(cipher.decrypt(USER, saved.getValue().getSecretCipher())).isEqualTo(Base32.decode(result.secret()));
            assertThat(result.secret()).hasSize(32);
            assertThat(result.otpauthUri())
                    .startsWith("otpauth://totp/StockSystem%3Auser1?secret=" + result.secret())
                    .contains("&issuer=StockSystem", "&algorithm=SHA1", "&digits=6", "&period=30");
        }

        @Test
        @DisplayName("켜기 전에 다시 시작하면 비밀값만 바꾼다 (앞의 QR 은 더 쓸 수 없음)")
        void restartBeforeEnable() {
            UserTotpEntity entity = givenTotp(false);
            String before = entity.getSecretCipher();

            service.setup(USER);

            assertThat(entity.getSecretCipher()).isNotEqualTo(before);
            assertThat(entity.isEnabled()).isFalse();
        }

        @Test
        @DisplayName("이미 켜져 있으면 409")
        void alreadyEnabled() {
            givenTotp(true);

            assertThatThrownBy(() -> service.setup(USER))
                    .isInstanceOf(ClientErrorException.class)
                    .extracting("status").isEqualTo(HttpStatus.CONFLICT);
        }
    }

    @Nested
    @DisplayName("켜기 (enable)")
    class Enable {

        @Test
        @DisplayName("OTP 앱의 번호가 맞으면 켜고, 복구 코드 10개를 만들어 해시만 저장한 뒤 원문을 돌려준다")
        void enable() {
            UserTotpEntity entity = givenTotp(false);

            List<String> codes = service.enable(USER, currentCode());

            assertThat(entity.isEnabled()).isTrue();
            assertThat(codes).hasSize(10).allMatch(code -> code.matches("[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{2}"));
            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<RecoveryCodeEntity>> saved = ArgumentCaptor.forClass(List.class);
            verify(recoveryCodeRepository).saveAll(saved.capture());
            assertThat(saved.getValue()).extracting(RecoveryCodeEntity::getCodeHash)
                    .containsExactlyElementsOf(codes.stream().map(c -> RecoveryCodes.hash(RecoveryCodes.normalize(c))).toList())
                    .doesNotContainAnyElementsOf(codes);
            verify(redisTemplate).execute(TotpService.ACCEPT_STEP_SCRIPT, List.of("totp:last:" + USER),
                    Long.toString(STEP), "120000");
            verify(redisTemplate).delete("totp:fail:" + USER);
        }

        @Test
        @DisplayName("번호가 틀리면 400 으로 거절하고 실패를 기록한다 (켜지지 않음)")
        void wrongCode() {
            UserTotpEntity entity = givenTotp(false);
            String wrong = currentCode().equals("000000") ? "000001" : "000000";

            assertThatThrownBy(() -> service.enable(USER, wrong)).isInstanceOf(TotpCodeMismatchException.class);

            assertThat(entity.isEnabled()).isFalse();
            verifyFailureRecorded();
            verify(recoveryCodeRepository, never()).saveAll(anyList());
        }

        @Test
        @DisplayName("같은 시간 단계의 번호를 이미 썼으면(재사용) 거절한다")
        void replayedCode() {
            givenTotp(false);
            givenStepAccepted(false);

            assertThatThrownBy(() -> service.enable(USER, currentCode())).isInstanceOf(TotpCodeMismatchException.class);
            verifyFailureRecorded();
        }

        @Test
        @DisplayName("등록을 시작하지 않았으면 400, 이미 켜져 있으면 409")
        void notSetUpOrAlreadyEnabled() {
            given(userTotpRepository.findById(USER)).willReturn(Optional.empty());
            assertThatThrownBy(() -> service.enable(USER, currentCode()))
                    .isInstanceOf(ClientErrorException.class)
                    .extracting("status").isEqualTo(HttpStatus.BAD_REQUEST);

            givenTotp(true);
            assertThatThrownBy(() -> service.enable(USER, currentCode()))
                    .isInstanceOf(ClientErrorException.class)
                    .extracting("status").isEqualTo(HttpStatus.CONFLICT);
        }
    }

    @Nested
    @DisplayName("확인 (로그인·추가 인증)")
    class Verify {

        @Test
        @DisplayName("켜져 있고 번호가 맞으면 통과하고 실패 기록을 지운다")
        void verifyCode() {
            givenTotp(true);

            service.verifyCode(USER, currentCode());

            verify(redisTemplate).delete("totp:fail:" + USER);
        }

        @Test
        @DisplayName("앞뒤 30초의 번호도 통과한다")
        void adjacentCode() {
            givenTotp(true);

            service.verifyCode(USER, TotpCodes.code(SECRET, NOW.getEpochSecond() - 30));

            verify(redisTemplate).execute(TotpService.ACCEPT_STEP_SCRIPT, List.of("totp:last:" + USER),
                    Long.toString(STEP - 1), "120000");
        }

        @Test
        @DisplayName("5번 이상 틀려 잠겼으면 번호를 확인하지 않고 429")
        void locked() {
            givenTotp(true);
            given(valueOps.get("totp:fail:" + USER)).willReturn("5");

            assertThatThrownBy(() -> service.verifyCode(USER, currentCode())).isInstanceOf(TotpLockedException.class);

            verify(redisTemplate, never()).execute(eq(TotpService.ACCEPT_STEP_SCRIPT), anyList(), anyString(), anyString());
        }

        @Test
        @DisplayName("2단계 인증을 켜지 않은 사용자는 400")
        void notEnabled() {
            givenTotp(false);

            assertThatThrownBy(() -> service.verifyCode(USER, currentCode()))
                    .isInstanceOf(ClientErrorException.class)
                    .extracting("status").isEqualTo(HttpStatus.BAD_REQUEST);
        }

        @Test
        @DisplayName("추가 인증(verifyCode)은 복구 코드를 받지 않는다")
        void verifyCodeRejectsRecoveryCode() {
            givenTotp(true);

            assertThatThrownBy(() -> service.verifyCode(USER, "ABCD-EFGH-JK")).isInstanceOf(TotpCodeMismatchException.class);

            verify(recoveryCodeRepository, never()).markUsed(anyString(), anyString(), any());
        }

        @Test
        @DisplayName("로그인(verifyCodeOrRecovery)은 복구 코드를 받고, 대소문자·'-' 를 가리지 않고 한 번만 쓴다")
        void recoveryCode() {
            givenTotp(true);
            String hash = RecoveryCodes.hash("ABCDEFGHJK");
            given(recoveryCodeRepository.markUsed(USER, hash, NOW)).willReturn(1, 0);

            service.verifyCodeOrRecovery(USER, "abcd-efgh-jk");
            assertThatThrownBy(() -> service.verifyCodeOrRecovery(USER, "ABCDEFGHJK"))
                    .isInstanceOf(TotpCodeMismatchException.class);

            verifyFailureRecorded();
        }

        @Test
        @DisplayName("키가 바뀌어 비밀값을 풀 수 없으면 OTP 는 실패로 보지만 복구 코드는 쓸 수 있다")
        void undecryptableSecret() {
            UserTotpEntity entity = UserTotpEntity.pending(USER,
                    new TotpSecretCipher(Base64.getEncoder().encodeToString(new byte[]{1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}), true, "jwt").encrypt(USER, SECRET), NOW);
            entity.enable(NOW);
            given(userTotpRepository.findById(USER)).willReturn(Optional.of(entity));
            given(recoveryCodeRepository.markUsed(eq(USER), anyString(), eq(NOW))).willReturn(1);

            assertThatThrownBy(() -> service.verifyCodeOrRecovery(USER, currentCode()))
                    .isInstanceOf(TotpCodeMismatchException.class);
            service.verifyCodeOrRecovery(USER, "ABCD-EFGH-JK");
        }
    }

    @Nested
    @DisplayName("끄기·복구 코드 재발급")
    class DisableAndRegenerate {

        @Test
        @DisplayName("OTP 번호로 끄면 비밀값과 복구 코드를 모두 지운다")
        void disableWithCode() {
            UserTotpEntity entity = givenTotp(true);

            service.disable(USER, currentCode());

            verify(recoveryCodeRepository).deleteByUsername(USER);
            verify(userTotpRepository).delete(entity);
        }

        @Test
        @DisplayName("복구 코드로도 끌 수 있다 (휴대폰을 잃어버린 경우)")
        void disableWithRecoveryCode() {
            UserTotpEntity entity = givenTotp(true);
            given(recoveryCodeRepository.markUsed(eq(USER), anyString(), eq(NOW))).willReturn(1);

            service.disable(USER, "ABCD-EFGH-JK");

            verify(userTotpRepository).delete(entity);
        }

        @Test
        @DisplayName("번호가 틀리면 끄지 않는다")
        void disableWrongCode() {
            givenTotp(true);

            assertThatThrownBy(() -> service.disable(USER, "ZZZZ-ZZZZ-ZZ")).isInstanceOf(TotpCodeMismatchException.class);

            verify(userTotpRepository, never()).delete(any());
        }

        @Test
        @DisplayName("재발급하면 기존 복구 코드를 모두 지운 뒤 새 10개를 만든다")
        void regenerate() {
            givenTotp(true);

            List<String> codes = service.regenerateRecoveryCodes(USER, currentCode());

            assertThat(codes).hasSize(10);
            InOrder order = inOrder(recoveryCodeRepository);
            order.verify(recoveryCodeRepository).deleteByUsername(USER);
            order.verify(recoveryCodeRepository).saveAll(anyList());
        }
    }

    @Test
    @DisplayName("관리자 해제: 비밀값·복구 코드·실패 기록을 지우고, 켜져 있었는지 돌려준다")
    void reset() {
        UserTotpEntity entity = givenTotp(true);

        assertThat(service.reset(USER)).isTrue();

        verify(recoveryCodeRepository).deleteByUsername(USER);
        verify(userTotpRepository).delete(entity);
        verify(redisTemplate).delete(List.of("totp:fail:" + USER, "totp:last:" + USER));
    }

    @Test
    @DisplayName("관리자 해제: 쓰지 않던 사용자면 false (등록 중이던 것은 지움)")
    void resetNotEnabled() {
        UserTotpEntity pending = givenTotp(false);

        assertThat(service.reset(USER)).isFalse();
        verify(userTotpRepository).delete(pending);
    }

    @Test
    @DisplayName("상태: 켜져 있으면 남은 복구 코드 개수, 꺼져 있으면 0")
    void status() {
        given(userTotpRepository.findById(USER)).willReturn(Optional.empty());
        assertThat(service.status(USER)).isEqualTo(new TotpService.Status(false, 0));

        givenTotp(true);
        given(recoveryCodeRepository.countByUsernameAndUsedAtIsNull(USER)).willReturn(7L);
        assertThat(service.status(USER)).isEqualTo(new TotpService.Status(true, 7));
    }
}
