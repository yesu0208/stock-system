package arile.toy.stocksystem.bffserver.security.totp;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TotpSecretCipherTest {

    private static final String JWT_SECRET = "test-jwt-secret";
    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);

    private final TotpSecretCipher cipher = new TotpSecretCipher(KEY, true, JWT_SECRET);

    private static byte[] secret() {
        byte[] secret = new byte[20];
        new SecureRandom().nextBytes(secret);
        return secret;
    }

    @Test
    @DisplayName("암호화한 값은 'v1:' 로 시작하고, 같은 사용자로 복호화하면 원래 비밀값이 된다")
    void roundTrip() {
        byte[] secret = secret();

        String stored = cipher.encrypt("user1", secret);

        assertThat(stored).startsWith("v1:");
        assertThat(cipher.decrypt("user1", stored)).isEqualTo(secret);
    }

    @Test
    @DisplayName("같은 비밀값도 암호화할 때마다 다른 값이 된다 (무작위 IV)")
    void randomIv() {
        byte[] secret = secret();

        assertThat(cipher.encrypt("user1", secret)).isNotEqualTo(cipher.encrypt("user1", secret));
    }

    @Test
    @DisplayName("다른 사용자 이름으로는 복호화되지 않는다 (사용자 이름을 AAD 로 묶음)")
    void boundToUsername() {
        String stored = cipher.encrypt("user1", secret());

        assertThatThrownBy(() -> cipher.decrypt("user2", stored))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("암호문이 한 글자라도 바뀌면 복호화되지 않는다")
    void tampered() {
        String stored = cipher.encrypt("user1", secret());
        byte[] raw = Base64.getDecoder().decode(stored.substring(3));
        raw[raw.length - 1] ^= 1;
        String tampered = "v1:" + Base64.getEncoder().encodeToString(raw);

        assertThatThrownBy(() -> cipher.decrypt("user1", tampered))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("다른 키로 암호화한 값은 복호화되지 않는다")
    void otherKey() {
        byte[] otherKey = new byte[32];
        otherKey[0] = 1;
        TotpSecretCipher other = new TotpSecretCipher(Base64.getEncoder().encodeToString(otherKey), true, JWT_SECRET);
        String stored = other.encrypt("user1", secret());

        assertThatThrownBy(() -> cipher.decrypt("user1", stored))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("버전 표시가 없거나 형식이 다르면 복호화하지 않는다")
    void unsupportedFormat() {
        assertThatThrownBy(() -> cipher.decrypt("user1", "plain-secret")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt("user1", "v1:@@@")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt("user1", "v1:AAAA")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt("user1", null)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("키가 필요한 설정(운영)에서 키가 없으면 만들어지지 않는다 → 서버가 뜨지 않음")
    void requiredKeyMissing() {
        assertThatThrownBy(() -> new TotpSecretCipher("", true, JWT_SECRET))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("required");
    }

    @Test
    @DisplayName("키가 32바이트가 아니거나 base64 가 아니면 만들어지지 않는다")
    void invalidKey() {
        String shortKey = Base64.getEncoder().encodeToString(new byte[16]);

        assertThatThrownBy(() -> new TotpSecretCipher(shortKey, false, JWT_SECRET))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 bytes");
        assertThatThrownBy(() -> new TotpSecretCipher("not base64!", false, JWT_SECRET))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("base64");
    }

    @Test
    @DisplayName("로컬·테스트에서 키가 없으면 JWT 키에서 만든 키로 대신하고, 같은 JWT 키면 같은 키가 된다")
    void derivedKeyWhenOptional() {
        TotpSecretCipher first = new TotpSecretCipher("", false, JWT_SECRET);
        TotpSecretCipher second = new TotpSecretCipher(null, false, JWT_SECRET);
        byte[] secret = secret();

        assertThat(second.decrypt("user1", first.encrypt("user1", secret))).isEqualTo(secret);
    }
}
