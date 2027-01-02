package arile.toy.stocksystem.bffserver.security.totp;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RecoveryCodesTest {

    @Test
    @DisplayName("서로 다른 코드 10개를 XXXX-XXXX-XX 형식으로 만든다 (헷갈리는 0·O·1·I·L 없음)")
    void generate() {
        List<String> codes = RecoveryCodes.generate();

        assertThat(codes).hasSize(10).doesNotHaveDuplicates()
                .allMatch(code -> code.matches("[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{2}"))
                .noneMatch(code -> code.matches(".*[01OIL].*"));
    }

    @Test
    @DisplayName("입력은 대소문자·'-'·공백을 가리지 않는다")
    void normalize() {
        assertThat(RecoveryCodes.normalize("abcd-efgh-jk")).isEqualTo("ABCDEFGHJK");
        assertThat(RecoveryCodes.normalize(" ABCD EFGH JK ")).isEqualTo("ABCDEFGHJK");
        assertThat(RecoveryCodes.normalize("ABCDEFGHJK")).isEqualTo("ABCDEFGHJK");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"ABCD-EFGH-J", "ABCD-EFGH-JKM", "ABCD-EFGH-J0", "ABCD-EFGH-JI", "123456"})
    @DisplayName("길이가 다르거나 쓰지 않는 글자가 있으면 null")
    void invalid(String input) {
        assertThat(RecoveryCodes.normalize(input)).isNull();
    }

    @Test
    @DisplayName("해시는 SHA-256 소문자 16진수 64글자이고, 같은 코드면 같은 해시")
    void hash() {
        String hash = RecoveryCodes.hash("ABCDEFGHJK");

        assertThat(hash).hasSize(64).matches("[0-9a-f]+").isEqualTo(RecoveryCodes.hash("ABCDEFGHJK"));
        assertThat(hash).isNotEqualTo(RecoveryCodes.hash("ABCDEFGHJM"));
    }
}
