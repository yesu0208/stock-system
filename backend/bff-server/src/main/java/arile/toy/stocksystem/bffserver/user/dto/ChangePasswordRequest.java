package arile.toy.stocksystem.bffserver.user.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ChangePasswordRequest(
        @NotEmpty @Size(max = 72) String currentPassword,   // 현재 비밀번호는 로그인과 같은 상한(72자)

        // 최대 64자·ASCII 만 (BCrypt 72바이트 제한)
        @NotEmpty
        @Size(min = 8, max = 64, message = "비밀번호는 8~64자여야 합니다")
        @Pattern(
                regexp = "^(?=.*[a-z])(?=.*[0-9])(?=.*[!@#$%^&*])[\\x21-\\x7E]+$",
                message = "비밀번호는 소문자, 숫자, 특수문자(!@#$%^&*)를 모두 포함한 영문·숫자·기호(공백·한글 제외)여야 합니다"
        )
        String newPassword
) {
}
