package arile.toy.stocksystem.bffserver.security.totp;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * OTP 비밀값을 DB 에 넣기 전에 암호화 (AES-256-GCM)
 *  - 저장 형식: "v1:" + base64(IV 12바이트 + 암호문 + 인증 태그 16바이트), 'v1' 은 키 버전 (키를 바꿀 때 옛 키로 읽을 수 있게)
 *  - 사용자 이름을 AAD 로 묶음: 다른 사용자 행에 암호문을 옮겨 넣으면 복호화가 실패함
 *  - 키: auth.totp.encryption-key (환경 변수 TOTP_ENC_KEY, base64 32바이트). DB 와 따로 보관하고, 한 번 정하면 바꾸지 않음
 *  - 운영(auth.totp.require-key: true)은 키가 없으면 서버가 뜨지 않음. 로컬·테스트만 JWT 키에서 만든 키로 대신함
 */
@Slf4j
@Component
public class TotpSecretCipher {

    static final String VERSION_PREFIX = "v1:";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public TotpSecretCipher(@Value("${auth.totp.encryption-key:}") String configuredKey,
                            @Value("${auth.totp.require-key:false}") boolean requireKey,
                            @Value("${jwt.secret-key}") String jwtSecret) {
        this.key = new SecretKeySpec(resolveKey(configuredKey, requireKey, jwtSecret), "AES");
    }

    static byte[] resolveKey(String configuredKey, boolean requireKey, String jwtSecret) {
        if (configuredKey != null && !configuredKey.isBlank()) {
            byte[] decoded;
            try {
                decoded = Base64.getDecoder().decode(configuredKey.trim());
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("auth.totp.encryption-key (TOTP_ENC_KEY) must be base64");
            }
            if (decoded.length != KEY_BYTES) {
                throw new IllegalStateException("auth.totp.encryption-key (TOTP_ENC_KEY) must be 32 bytes (openssl rand -base64 32)");
            }
            return decoded;
        }
        if (requireKey) {
            throw new IllegalStateException("auth.totp.encryption-key (TOTP_ENC_KEY) is required");
        }
        log.warn("TOTP_ENC_KEY is not set. Deriving the TOTP encryption key from the JWT key (local/test only).");
        try {
            return MessageDigest.getInstance("SHA-256").digest((jwtSecret + ":totp").getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public String encrypt(String username, byte[] secret) {
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(username.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(secret);
            ByteArrayOutputStream stored = new ByteArrayOutputStream();
            stored.writeBytes(iv);
            stored.writeBytes(encrypted);
            return VERSION_PREFIX + Base64.getEncoder().encodeToString(stored.toByteArray());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("TOTP secret encryption failed", e);
        }
    }

    /**
     * @throws IllegalStateException 형식이 다르거나, 다른 키·다른 사용자로 암호화됐거나, 값이 바뀐 경우
     */
    public byte[] decrypt(String username, String stored) {
        if (stored == null || !stored.startsWith(VERSION_PREFIX)) {
            throw new IllegalStateException("Unsupported TOTP secret format");
        }
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(stored.substring(VERSION_PREFIX.length()));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Unsupported TOTP secret format");
        }
        if (raw.length < IV_BYTES + TAG_BITS / 8) {
            throw new IllegalStateException("Unsupported TOTP secret format");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, raw, 0, IV_BYTES));
            cipher.updateAAD(username.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(raw, IV_BYTES, raw.length - IV_BYTES);
        } catch (AEADBadTagException e) {
            throw new IllegalStateException("TOTP secret could not be verified");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("TOTP secret decryption failed", e);
        }
    }
}
