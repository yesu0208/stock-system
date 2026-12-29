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

        // 최대 64자·ASCII 만 (BCrypt 는 72바이트를 넘으면 encode 가 예외를 던져 500 이 됨)
        @NotEmpty
        @Size(min = 8, max = 64, message = "비밀번호는 8~64자여야 합니다")
        @Pattern(
                regexp = "^(?=.*[a-z])(?=.*[0-9])(?=.*[!@#$%^&*])[\\x21-\\x7E]+$",
                message = "비밀번호는 소문자, 숫자, 특수문자(!@#$%^&*)를 모두 포함한 영문·숫자·기호(공백·한글 제외)여야 합니다"
        )
        String password
) {
}
