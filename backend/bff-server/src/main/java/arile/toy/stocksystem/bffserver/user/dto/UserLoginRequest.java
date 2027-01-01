package arile.toy.stocksystem.bffserver.user.dto;


import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import static arile.toy.stocksystem.bffserver.user.dto.UserInputRules.PASSWORD_MAX_LENGTH;
import static arile.toy.stocksystem.bffserver.user.dto.UserInputRules.USERNAME_MAX_LENGTH;

public record UserLoginRequest(
        // 길이 상한은 가입 규칙과 같음 (UserInputRules)
        @NotEmpty @Size(max = USERNAME_MAX_LENGTH) String username,
        @NotEmpty @Size(max = PASSWORD_MAX_LENGTH) String password) {
}
