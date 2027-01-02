package arile.toy.stocksystem.bffserver.account.reset;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 계좌 초기화 (되돌릴 수 없어 둘 다 추가 인증 필요, StepUpInterceptor)
 *  POST /api/v1/account/reset                       본인 계좌
 *  POST /api/v1/admin/users/{username}/account-reset 관리자 (ROLE_ADMIN, 접근 기록 AdminAuditInterceptor)
 */
@RestController
@RequiredArgsConstructor
public class AccountResetController {

    private final AccountResetService accountResetService;

    @PostMapping("/api/v1/account/reset")
    public ResponseEntity<Void> resetMine(@AuthenticationPrincipal UserDetails user) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        accountResetService.reset(user.getUsername());
        return ResponseEntity.ok().build();
    }

    @PostMapping("/api/v1/admin/users/{username}/account-reset")
    public ResponseEntity<Void> resetByAdmin(@PathVariable String username) {
        accountResetService.reset(username);
        return ResponseEntity.ok().build();
    }
}
