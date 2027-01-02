package arile.toy.stocksystem.bffserver.security.stepup.dto;

/** 추가 인증 토큰 (요청 헤더 X-Step-Up-Token 으로 보냄) */
public record StepUpResponse(String stepUpToken, long expiresInSeconds) {
}
