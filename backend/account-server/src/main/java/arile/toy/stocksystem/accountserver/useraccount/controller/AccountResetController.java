package arile.toy.stocksystem.accountserver.useraccount.controller;

import arile.toy.stocksystem.accountserver.batch.service.BatchLockGuard;
import arile.toy.stocksystem.accountserver.useraccount.service.AccountResetService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 내부 API: 계좌 초기화 (bff 가 장 마감·미체결 없음 확인 후 호출)
 * 레버리지 이자·등급 배치와 겹치지 않게 배치 락을 잠깐 잡고 실행 (못 잡으면 409 → 배치가 끝난 뒤 다시)
 */
@RestController
@RequestMapping("/internal/accounts")
@RequiredArgsConstructor
public class AccountResetController {

    private final AccountResetService accountResetService;
    private final BatchLockGuard batchLockGuard;

    @PostMapping("/{username}/reset")
    public ResponseEntity<Void> reset(@PathVariable String username) {
        return batchLockGuard.runExclusive("ACCOUNT_RESET", () -> accountResetService.reset(username))
                .map(found -> found
                        ? ResponseEntity.ok().<Void>build()
                        : ResponseEntity.notFound().<Void>build())
                .orElseGet(() -> ResponseEntity.status(HttpStatus.CONFLICT).build());
    }
}
