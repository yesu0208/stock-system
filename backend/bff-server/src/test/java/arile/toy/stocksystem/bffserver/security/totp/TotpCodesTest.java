package arile.toy.stocksystem.bffserver.security.totp;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TotpCodesTest {

    // RFC 6238 부록 B 의 SHA-1 검증용 비밀값
    private static final byte[] RFC_SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Nested
    @DisplayName("번호 계산")
    class Code {

        @ParameterizedTest(name = "{0}초 → {1}")
        @CsvSource({
                "59,          287082",   // RFC 8자리 94287082
                "1111111109,  081804",   // 07081804
                "1111111111,  050471",   // 14050471
                "1234567890,  005924",   // 89005924
                "2000000000,  279037",   // 69279037
                "20000000000, 353130",   // 65353130
        })
        @DisplayName("RFC 6238 부록 B 검증 값과 같은 번호를 만든다 (8자리 값의 뒤 6자리)")
        void rfc6238Vectors(long epochSecond, String expected) {
            assertThat(TotpCodes.code(RFC_SECRET, epochSecond)).isEqualTo(expected);
        }

        @Test
        @DisplayName("같은 30초 구간에서는 같은 번호, 다음 구간에서는 다른 번호")
        void samePeriodSameCode() {
            long start = 1_800_000_000L;   // 30 의 배수

            assertThat(TotpCodes.code(RFC_SECRET, start + 29)).isEqualTo(TotpCodes.code(RFC_SECRET, start));
            assertThat(TotpCodes.code(RFC_SECRET, start + 30)).isNotEqualTo(TotpCodes.code(RFC_SECRET, start));
        }

        @Test
        @DisplayName("번호는 항상 숫자 6자리 (앞자리 0 도 채움)")
        void alwaysSixDigits() {
            assertThat(TotpCodes.code(RFC_SECRET, 1234567890L)).isEqualTo("005924");
            for (long t = 0; t < 3000 * 30L; t += 30) {
                assertThat(TotpCodes.code(RFC_SECRET, t)).matches("\\d{6}");
            }
        }

        @Test
        @DisplayName("시간 단계는 유닉스 시각을 30으로 나눈 몫")
        void step() {
            assertThat(TotpCodes.step(59)).isEqualTo(1);
            assertThat(TotpCodes.step(60)).isEqualTo(2);
            assertThat(TotpCodes.step(1_798_879_380L)).isEqualTo(59_962_646L);
        }
    }

    @Nested
    @DisplayName("번호 확인")
    class Matching {

        private final long now = 1_800_000_015L;
        private final long current = TotpCodes.step(now);

        @Test
        @DisplayName("현재 구간 번호가 맞으면 현재 구간 번호를 돌려준다")
        void currentStep() {
            String code = TotpCodes.code(RFC_SECRET, now);

            assertThat(TotpCodes.matchingStep(RFC_SECRET, code, now, 1)).isEqualTo(current);
        }

        @Test
        @DisplayName("앞뒤 30초(window 1) 구간의 번호도 통과하고 그 구간 번호를 돌려준다")
        void adjacentSteps() {
            String previous = TotpCodes.code(RFC_SECRET, now - 30);
            String next = TotpCodes.code(RFC_SECRET, now + 30);

            assertThat(TotpCodes.matchingStep(RFC_SECRET, previous, now, 1)).isEqualTo(current - 1);
            assertThat(TotpCodes.matchingStep(RFC_SECRET, next, now, 1)).isEqualTo(current + 1);
        }

        @Test
        @DisplayName("60초 넘게 떨어진 구간의 번호는 거부한다")
        void outsideWindow() {
            String tooOld = TotpCodes.code(RFC_SECRET, now - 60);
            String tooNew = TotpCodes.code(RFC_SECRET, now + 60);

            assertThat(TotpCodes.matchingStep(RFC_SECRET, tooOld, now, 1)).isEqualTo(-1);
            assertThat(TotpCodes.matchingStep(RFC_SECRET, tooNew, now, 1)).isEqualTo(-1);
        }

        @Test
        @DisplayName("다른 비밀값으로 만든 번호는 거부한다")
        void otherSecret() {
            byte[] other = new byte[20];
            new SecureRandom().nextBytes(other);
            String code = TotpCodes.code(other, now);

            // 우연히 같을 확률이 있으므로 실제로 다를 때만 확인
            if (!code.equals(TotpCodes.code(RFC_SECRET, now))
                    && !code.equals(TotpCodes.code(RFC_SECRET, now - 30))
                    && !code.equals(TotpCodes.code(RFC_SECRET, now + 30))) {
                assertThat(TotpCodes.matchingStep(RFC_SECRET, code, now, 1)).isEqualTo(-1);
            }
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"12345", "1234567", "12a456", " 123456", "123456 ", "１２３４５６"})
        @DisplayName("숫자 6자리가 아닌 입력은 계산하지 않고 거부한다")
        void invalidFormat(String input) {
            assertThat(TotpCodes.matchingStep(RFC_SECRET, input, now, 1)).isEqualTo(-1);
        }
    }

    @Nested
    @DisplayName("Base32")
    class Base32Test {

        @ParameterizedTest(name = "\"{0}\" → {1}")
        @CsvSource({
                "f,      MY",
                "fo,     MZXQ",
                "foo,    MZXW6",
                "foob,   MZXW6YQ",
                "fooba,  MZXW6YTB",
                "foobar, MZXW6YTBOI",
        })
        @DisplayName("RFC 4648 예시와 같게 만든다 (패딩 없음)")
        void rfc4648Vectors(String plain, String encoded) {
            byte[] bytes = plain.getBytes(StandardCharsets.US_ASCII);

            assertThat(Base32.encode(bytes)).isEqualTo(encoded);
            assertThat(Base32.decode(encoded)).isEqualTo(bytes);
        }

        @Test
        @DisplayName("20바이트 비밀값은 32글자가 되고, 되돌리면 원래 값이 된다")
        void roundTrip() {
            byte[] secret = new byte[20];
            new SecureRandom().nextBytes(secret);

            String encoded = Base32.encode(secret);

            assertThat(encoded).hasSize(32).matches("[A-Z2-7]+");
            assertThat(Base32.decode(encoded)).isEqualTo(secret);
        }

        @Test
        @DisplayName("읽을 때 소문자·공백·끝의 '=' 를 허용한다")
        void lenientDecode() {
            byte[] expected = "foobar".getBytes(StandardCharsets.US_ASCII);

            assertThat(Base32.decode("mzxw 6ytb oi")).isEqualTo(expected);
            assertThat(Base32.decode("MZXW6YTBOI======")).isEqualTo(expected);
        }

        @Test
        @DisplayName("알파벳에 없는 글자(0·1·8·9 등)는 예외")
        void invalidCharacter() {
            assertThatThrownBy(() -> Base32.decode("MZXW1YTB"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
