package arile.toy.stocksystem.bffserver.security.totp.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** OTP 번호(6자리) 또는 복구 코드(XXXX-XXXX-XX) */
public record TotpCodeRequest(
        @NotBlank @Size(max = 20) String code
) {
}
