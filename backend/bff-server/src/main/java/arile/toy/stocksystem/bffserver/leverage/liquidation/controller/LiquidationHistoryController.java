package arile.toy.stocksystem.bffserver.leverage.liquidation.controller;

import arile.toy.stocksystem.bffserver.admin.service.AdminAccessService;
import arile.toy.stocksystem.bffserver.leverage.liquidation.client.LiquidationHistoryApiClient;
import arile.toy.stocksystem.bffserver.leverage.liquidation.dto.LiquidationHistoryResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("api/v1/users/liquidations")
@RequiredArgsConstructor
public class LiquidationHistoryController {

    private final LiquidationHistoryApiClient liquidationHistoryApiClient;
    private final AdminAccessService adminAccessService;

    // 강제 청산(반대매매) 내역, 최신순. 일반 사용자는 본인 것만, 관리자는 username 으로 다른 사용자 것도 조회
    @GetMapping
    public ResponseEntity<LiquidationHistoryResponse> getHistory(
            @AuthenticationPrincipal UserDetails user,
            @RequestParam(required = false) String username,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        String targetUsername = adminAccessService.resolveTargetUsername(user, username);

        var response = liquidationHistoryApiClient.getHistory(targetUsername, page, size);

        return response != null ? ResponseEntity.ok(response) : ResponseEntity.internalServerError().build();
    }
}
