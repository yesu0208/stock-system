package arile.toy.stocksystem.bffserver.security.controller;

import arile.toy.stocksystem.bffserver.security.stepup.StepUpService;
import arile.toy.stocksystem.bffserver.security.stepup.dto.StepUpMethodResponse;
import arile.toy.stocksystem.bffserver.security.stepup.dto.StepUpRequest;
import arile.toy.stocksystem.bffserver.security.stepup.dto.StepUpResponse;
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
 * 추가 인증(step-up) (로그인 필요)
 *  GET  /api/v1/auth/step-up  → {method: OTP | PASSWORD}
 *  POST /api/v1/auth/step-up  {code} 또는 {password} → {stepUpToken, expiresInSeconds}
 * 틀리면 400, 잠기면 429
 */
@RestController
@RequestMapping("/api/v1/auth/step-up")
@RequiredArgsConstructor
public class StepUpController {

    private final StepUpService stepUpService;

    @GetMapping
    public ResponseEntity<StepUpMethodResponse> method(@AuthenticationPrincipal UserDetails user) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(new StepUpMethodResponse(stepUpService.method(user.getUsername())));
    }

    @PostMapping
    public ResponseEntity<StepUpResponse> stepUp(@Valid @RequestBody StepUpRequest request,
                                                 @AuthenticationPrincipal UserDetails user) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        StepUpService.Issued issued = stepUpService.issue(user.getUsername(), request.code(), request.password());
        return ResponseEntity.ok(new StepUpResponse(issued.token(), issued.ttl().toSeconds()));
    }
}
