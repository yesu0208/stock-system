package arile.toy.stocksystem.bffserver.security.totp;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * TOTP (RFC 6238) 번호 계산: HMAC-SHA1, 30초, 6자리 — Google Authenticator 등 OTP 앱과 같은 방식
 *  1) 시간 단계 T = 유닉스 시각(초) / 30
 *  2) HMAC-SHA1(비밀값, T 를 8바이트로) → 20바이트
 *  3) 마지막 바이트의 하위 4비트를 위치로 삼아 4바이트를 정수로 꺼냄 (맨 앞 1비트 버림, RFC 4226 동적 절단)
 *  4) 그 정수를 1,000,000 으로 나눈 나머지 → 6자리 (앞자리 0 채움)
 */
public final class TotpCodes {

    public static final int PERIOD_SECONDS = 30;
    public static final int DIGITS = 6;

    private static final int MODULUS = 1_000_000;
    private static final String ALGORITHM = "HmacSHA1";
    private static final Pattern FORMAT = Pattern.compile("\\d{" + DIGITS + "}");

    private TotpCodes() {
    }

    /** 유닉스 시각(초)이 속한 30초 구간 번호 */
    public static long step(long epochSecond) {
        return Math.floorDiv(epochSecond, PERIOD_SECONDS);
    }

    /** 이 시각의 번호 */
    public static String code(byte[] secret, long epochSecond) {
        return codeAtStep(secret, step(epochSecond));
    }

    /**
     * 입력한 번호가 현재 구간 앞뒤 window 구간 안에서 맞으면 그 구간 번호, 아니면 -1
     *  - 휴대폰 시계가 조금 틀려도 통과하도록 앞뒤 구간까지 허용 (window = 1 이면 앞뒤 30초)
     *  - 허용 구간을 모두 계산하고 시간이 일정한 비교를 써서, 응답 시간으로 번호나 맞은 구간을 알 수 없게 함
     *  - 돌려준 구간 번호로 같은 번호의 재사용을 막음 (TotpService)
     */
    public static long matchingStep(byte[] secret, String input, long epochSecond, int window) {
        if (input == null || !FORMAT.matcher(input).matches()) {
            return -1;
        }
        byte[] given = input.getBytes(StandardCharsets.US_ASCII);
        long current = step(epochSecond);
        long matched = -1;
        for (long candidate = current - window; candidate <= current + window; candidate++) {
            byte[] expected = codeAtStep(secret, candidate).getBytes(StandardCharsets.US_ASCII);
            if (MessageDigest.isEqual(expected, given)) {
                matched = candidate;
            }
        }
        return matched;
    }

    static String codeAtStep(byte[] secret, long step) {
        byte[] hash = hmac(secret, ByteBuffer.allocate(Long.BYTES).putLong(step).array());
        int offset = hash[hash.length - 1] & 0x0F;
        int binary = ((hash[offset] & 0x7F) << 24)
                | ((hash[offset + 1] & 0xFF) << 16)
                | ((hash[offset + 2] & 0xFF) << 8)
                | (hash[offset + 3] & 0xFF);
        // 기본 로케일에 따라 숫자가 다른 문자로 나오지 않게 ROOT 로
        return String.format(Locale.ROOT, "%0" + DIGITS + "d", binary % MODULUS);
    }

    private static byte[] hmac(byte[] secret, byte[] message) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret, ALGORITHM));
            return mac.doFinal(message);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("TOTP HMAC failed", e);
        }
    }
}
