package arile.toy.stocksystem.bffserver.user.dto;

import java.util.regex.Pattern;

/**
 * 아이디·비밀번호 입력 규칙 (화면 utils/passwordRule.ts·SignupPage 와 같음)
 * 요청 DTO 의 검증 애너테이션과 관리자 계정 초기화가 같은 값을 씀
 */
public final class UserInputRules {

    public static final int USERNAME_MIN_LENGTH = 4;
    public static final int USERNAME_MAX_LENGTH = 20;
    public static final String USERNAME_PATTERN = "^[a-z0-9]+$";
    public static final String USERNAME_MESSAGE = "아이디는 소문자, 숫자만 가능";

    // 8~20자, 영어 소문자·숫자·특수문자(!@#$%^&*)만, 세 가지 모두 포함
    public static final int PASSWORD_MIN_LENGTH = 8;
    public static final int PASSWORD_MAX_LENGTH = 20;
    public static final String PASSWORD_PATTERN = "^(?=.*[a-z])(?=.*[0-9])(?=.*[!@#$%^&*])[a-z0-9!@#$%^&*]+$";
    public static final String PASSWORD_LENGTH_MESSAGE = "비밀번호는 8~20자여야 합니다";
    public static final String PASSWORD_MESSAGE = "비밀번호는 영어 소문자, 숫자, 특수문자(!@#$%^&*)만 쓰고 세 가지를 모두 포함해야 합니다";

    private static final Pattern USERNAME_REGEX = Pattern.compile(USERNAME_PATTERN);
    private static final Pattern PASSWORD_REGEX = Pattern.compile(PASSWORD_PATTERN);

    private UserInputRules() {
    }

    public static boolean isValidUsername(String username) {
        return username != null
                && username.length() >= USERNAME_MIN_LENGTH && username.length() <= USERNAME_MAX_LENGTH
                && USERNAME_REGEX.matcher(username).matches();
    }

    public static boolean isValidPassword(String password) {
        return password != null
                && password.length() >= PASSWORD_MIN_LENGTH && password.length() <= PASSWORD_MAX_LENGTH
                && PASSWORD_REGEX.matcher(password).matches();
    }
}
