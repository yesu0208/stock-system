package arile.toy.stocksystem.bffserver.security.totp.dto;

import java.util.List;

/** 복구 코드 원문 (발급할 때 이 응답으로 한 번만 보여 줌, 서버에는 해시만 남음) */
public record RecoveryCodesResponse(List<String> recoveryCodes) {
}
