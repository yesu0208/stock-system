package arile.toy.stocksystem.bffserver.user.dto;


import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

public record UserLoginRequest(
        // 길이 상한: 아이디 20자(가입 규칙), 비밀번호 72자(BCrypt 한도)
        // 새 비밀번호는 64자까지만 받지만, 예전 가입자(상한 없던 시절)가 65~72자로 만들었을 수 있어 로그인은 72자까지
        @NotEmpty @Size(max = 20) String username,
        @NotEmpty @Size(max = 72) String password) {
}
