package arile.toy.stocksystem.bffserver.security.stepup.dto;

import jakarta.validation.constraints.Size;

import static arile.toy.stocksystem.bffserver.user.dto.UserInputRules.PASSWORD_MAX_LENGTH;

/** 추가 인증: 2단계 인증 사용자는 code(OTP 6자리), 아니면 password */
public record StepUpRequest(
        @Size(max = 20) String code,
        @Size(max = PASSWORD_MAX_LENGTH) String password
) {
}
