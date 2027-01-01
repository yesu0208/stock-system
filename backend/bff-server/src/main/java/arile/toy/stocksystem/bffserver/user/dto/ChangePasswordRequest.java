package arile.toy.stocksystem.bffserver.user.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import static arile.toy.stocksystem.bffserver.user.dto.UserInputRules.*;

public record ChangePasswordRequest(
        @NotEmpty @Size(max = PASSWORD_MAX_LENGTH) String currentPassword,   // 현재 비밀번호는 로그인과 같은 상한

        // 규칙은 UserInputRules (화면 utils/passwordRule.ts 와 같음)
        @NotEmpty
        @Size(min = PASSWORD_MIN_LENGTH, max = PASSWORD_MAX_LENGTH, message = PASSWORD_LENGTH_MESSAGE)
        @Pattern(regexp = PASSWORD_PATTERN, message = PASSWORD_MESSAGE)
        String newPassword
) {
}
