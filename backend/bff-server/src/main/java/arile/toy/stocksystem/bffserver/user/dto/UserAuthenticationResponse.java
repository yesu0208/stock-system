package arile.toy.stocksystem.bffserver.user.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 로그인 응답
 *  - 2단계 인증을 안 쓰는 사용자: {accessToken}
 *  - 2단계 인증을 쓰는 사용자: {otpRequired: true, otpTicket} → POST /users/authenticate/otp 로 OTP 번호를 보내야 토큰을 받음
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record UserAuthenticationResponse(String accessToken, Boolean otpRequired, String otpTicket) {

    public UserAuthenticationResponse(String accessToken) {
        this(accessToken, null, null);
    }

    public static UserAuthenticationResponse otpRequired(String otpTicket) {
        return new UserAuthenticationResponse(null, true, otpTicket);
    }
}
