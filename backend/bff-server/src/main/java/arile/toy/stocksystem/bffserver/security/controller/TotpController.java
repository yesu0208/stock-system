package arile.toy.stocksystem.bffserver.security.controller;

import arile.toy.stocksystem.bffserver.security.totp.TotpService;
import arile.toy.stocksystem.bffserver.security.totp.dto.RecoveryCodesResponse;
import arile.toy.stocksystem.bffserver.security.totp.dto.TotpCodeRequest;
import arile.toy.stocksystem.bffserver.security.totp.dto.TotpSetupResponse;
import arile.toy.stocksystem.bffserver.security.totp.dto.TotpStatusResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 2단계 인증(TOTP) 설정 (로그인 필요)
 *  GET  /api/v1/auth/totp                 {enabled, recoveryCodesLeft}
 *  POST /api/v1/auth/totp/setup           → {secret, otpauthUri} (OTP 앱 등록, 아직 꺼짐)
 *  POST /api/v1/auth/totp/enable          {code} → {recoveryCodes} (켬, 복구 코드는 이때 한 번만)
 *  POST /api/v1/auth/totp/disable         {code 또는 복구 코드} → 204
 *  POST /api/v1/auth/totp/recovery-codes  {code 또는 복구 코드} → {recoveryCodes} (이전 코드는 모두 무효)
 * 번호가 틀리면 400, 5번 틀려 잠기면 429
 */
@RestController
@RequestMapping("/api/v1/auth/totp")
@RequiredArgsConstructor
public class TotpController {

    private final TotpService totpService;

    @GetMapping
    public ResponseEntity<TotpStatusResponse> status(@AuthenticationPrincipal UserDetails user) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        TotpService.Status status = totpService.status(user.getUsername());
        return ResponseEntity.ok(new TotpStatusResponse(status.enabled(), status.recoveryCodesLeft()));
    }

    @PostMapping("/setup")
    public ResponseEntity<TotpSetupResponse> setup(@AuthenticationPrincipal UserDetails user) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        TotpService.SetupResult result = totpService.setup(user.getUsername());
        return ResponseEntity.ok(new TotpSetupResponse(result.secret(), result.otpauthUri()));
    }

    @PostMapping("/enable")
    public ResponseEntity<RecoveryCodesResponse> enable(@Valid @RequestBody TotpCodeRequest request,
                                                        @AuthenticationPrincipal UserDetails user) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(new RecoveryCodesResponse(totpService.enable(user.getUsername(), request.code())));
    }

    @PostMapping("/disable")
    public ResponseEntity<Void> disable(@Valid @RequestBody TotpCodeRequest request,
                                        @AuthenticationPrincipal UserDetails user) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        totpService.disable(user.getUsername(), request.code());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/recovery-codes")
    public ResponseEntity<RecoveryCodesResponse> regenerateRecoveryCodes(@Valid @RequestBody TotpCodeRequest request,
                                                                         @AuthenticationPrincipal UserDetails user) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(new RecoveryCodesResponse(
                totpService.regenerateRecoveryCodes(user.getUsername(), request.code())));
    }
}
