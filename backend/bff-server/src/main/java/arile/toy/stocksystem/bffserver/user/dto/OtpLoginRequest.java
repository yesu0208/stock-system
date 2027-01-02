package arile.toy.stocksystem.bffserver.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 로그인 2단계: 확인표와 OTP 번호(6자리) 또는 복구 코드 */
public record OtpLoginRequest(
        @NotBlank @Size(max = 64) String otpTicket,
        @NotBlank @Size(max = 20) String code
) {
}
