package arile.toy.stocksystem.bffserver.user.dto;


import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import static arile.toy.stocksystem.bffserver.user.dto.UserInputRules.*;

public record UserSignUpRequest(
        @NotEmpty
        @Size(min = USERNAME_MIN_LENGTH, max = USERNAME_MAX_LENGTH)
        @Pattern(regexp = USERNAME_PATTERN, message = USERNAME_MESSAGE)
        String username,

        @NotEmpty
        @Size(min = 2, max = 10)
        @Pattern(regexp = "^[a-z0-9가-힣]+$", message = "닉네임은 영어 소문자, 한글, 숫자만 가능")
        String nickname,

        // 규칙은 UserInputRules (화면 utils/passwordRule.ts 와 같음)
        @NotEmpty
        @Size(min = PASSWORD_MIN_LENGTH, max = PASSWORD_MAX_LENGTH, message = PASSWORD_LENGTH_MESSAGE)
        @Pattern(regexp = PASSWORD_PATTERN, message = PASSWORD_MESSAGE)
        String password
) {
}
