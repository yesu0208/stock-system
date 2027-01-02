package arile.toy.stocksystem.bffserver.security.totp;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 2단계 인증 복구 코드: 휴대폰(OTP 앱)이 없을 때 쓰는 일회용 코드
 *  - 10글자 무작위 (헷갈리는 0·O·1·I·L 제외 31글자, 약 50비트), 읽기 쉽게 XXXX-XXXX-XX
 *  - 입력은 대소문자·'-'·공백을 가리지 않음
 *  - 무작위 값이 충분히 길어 느린 해시(BCrypt) 없이 SHA-256 으로 저장 (사전 공격으로 찾을 수 없음)
 */
public final class RecoveryCodes {

    public static final int COUNT = 10;
    static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    static final int LENGTH = 10;

    private static final SecureRandom RANDOM = new SecureRandom();

    private RecoveryCodes() {
    }

    /** 새 복구 코드 COUNT 개 (보여 주는 형식) */
    public static List<String> generate() {
        List<String> codes = new ArrayList<>(COUNT);
        while (codes.size() < COUNT) {
            String code = format(random());
            if (!codes.contains(code)) {
                codes.add(code);
            }
        }
        return codes;
    }

    /** 입력을 비교용 형식(대문자 10글자)으로, 형식이 맞지 않으면 null */
    public static String normalize(String input) {
        if (input == null) {
            return null;
        }
        String normalized = input.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        if (normalized.length() != LENGTH) {
            return null;
        }
        for (int i = 0; i < normalized.length(); i++) {
            if (ALPHABET.indexOf(normalized.charAt(i)) < 0) {
                return null;
            }
        }
        return normalized;
    }

    /** 비교용 형식 코드의 SHA-256 (소문자 16진수 64글자) */
    public static String hash(String normalized) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String random() {
        StringBuilder code = new StringBuilder(LENGTH);
        for (int i = 0; i < LENGTH; i++) {
            code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }

    private static String format(String code) {
        return code.substring(0, 4) + "-" + code.substring(4, 8) + "-" + code.substring(8);
    }
}
