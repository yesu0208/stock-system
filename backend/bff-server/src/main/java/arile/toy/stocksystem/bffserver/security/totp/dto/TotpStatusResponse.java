package arile.toy.stocksystem.bffserver.security.totp.dto;

public record TotpStatusResponse(boolean enabled, long recoveryCodesLeft) {
}
