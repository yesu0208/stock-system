package arile.toy.stocksystem.bffserver.user.dto;


import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record UserSignUpRequest(
        @NotEmpty
        @Size(min = 4, max = 20)
        @Pattern(regexp = "^[a-z0-9]+$", message = "아이디는 소문자, 숫자만 가능")
        String username,

        @NotEmpty
        @Size(min = 2, max = 10)
        @Pattern(regexp = "^[a-z0-9가-힣]+$", message = "닉네임은 영어 소문자, 한글, 숫자만 가능")
        String nickname,

        // 화면(utils/passwordRule.ts)과 같은 규칙: 8~20자, 영어 소문자·숫자·특수문자(!@#$%^&*)만, 세 가지 모두 포함
        @NotEmpty
        @Size(min = 8, max = 20, message = "비밀번호는 8~20자여야 합니다")
        @Pattern(
                regexp = "^(?=.*[a-z])(?=.*[0-9])(?=.*[!@#$%^&*])[a-z0-9!@#$%^&*]+$",
                message = "비밀번호는 영어 소문자, 숫자, 특수문자(!@#$%^&*)만 쓰고 세 가지를 모두 포함해야 합니다"
        )
        String password
) {
}
