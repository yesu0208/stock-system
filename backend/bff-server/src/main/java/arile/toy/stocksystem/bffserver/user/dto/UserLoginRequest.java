package arile.toy.stocksystem.bffserver.user.dto;


import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

public record UserLoginRequest(
        // 길이 상한: 아이디 20자, 비밀번호 20자 (가입 규칙과 같음)
        @NotEmpty @Size(max = 20) String username,
        @NotEmpty @Size(max = 20) String password) {
}
