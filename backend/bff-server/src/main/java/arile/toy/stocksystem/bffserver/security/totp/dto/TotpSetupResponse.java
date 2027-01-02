package arile.toy.stocksystem.bffserver.security.totp.dto;

/** OTP 앱 등록용 키(Base32)와 otpauth 주소 (화면이 QR 로 그림) */
public record TotpSetupResponse(String secret, String otpauthUri) {
}
