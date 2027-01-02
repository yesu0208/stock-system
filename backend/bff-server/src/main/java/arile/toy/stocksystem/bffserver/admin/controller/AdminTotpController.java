package arile.toy.stocksystem.bffserver.admin.controller;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import arile.toy.stocksystem.bffserver.security.totp.TotpService;
import arile.toy.stocksystem.bffserver.security.totp.dto.TotpStatusResponse;
import arile.toy.stocksystem.bffserver.user.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 관리자 2단계 인증 조회·해제
 *  GET /api/v1/admin/users/{username}/totp → 사용 여부·남은 복구 코드 수 (문의 대응: 복구 코드가 남았으면 해제 대신 복구 코드로 로그인 안내)
 *
 * 해제: 휴대폰(OTP 앱)과 복구 코드를 모두 잃은 사용자를 위한 마지막 수단
 *  POST /api/v1/admin/users/{username}/totp-reset → 204
 *  - ROLE_ADMIN + 관리자 본인의 추가 인증 필요 (StepUpInterceptor), 접근 기록 ADMIN_AUDIT
 *  - 비밀값·복구 코드를 지우고 그 사용자의 세션을 모두 끊음 (해제된 틈에 로그인해 있던 누군가가 남지 않게)
 *  - 사용자는 비밀번호로만 로그인한 뒤 다시 등록함. 관리자는 해제 전에 시스템 밖에서 본인 확인을 해야 함
 */
@RestController
@RequestMapping("api/v1/admin/users")
@RequiredArgsConstructor
public class AdminTotpController {

    private final TotpService totpService;
    private final UserService userService;

    @GetMapping("/{username}/totp")
    public ResponseEntity<TotpStatusResponse> status(@PathVariable String username) {
        TotpService.Status status = totpService.status(username);
        return ResponseEntity.ok(new TotpStatusResponse(status.enabled(), status.recoveryCodesLeft()));
    }

    @PostMapping("/{username}/totp-reset")
    public ResponseEntity<Void> resetTotp(@PathVariable String username) {
        if (!totpService.reset(username)) {
            throw new ClientErrorException(HttpStatus.CONFLICT, "이 사용자는 2단계 인증을 쓰고 있지 않습니다.");
        }
        userService.revokeAllSessions(username, "admin totp reset");
        return ResponseEntity.noContent().build();
    }
}
