package arile.toy.stocksystem.bffserver.market.halt;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 관리자 긴급 차단 API — /api/v1/admin/** 는 SecurityConfig 에서 ROLE_ADMIN 만 (접근 기록: AdminAuditInterceptor)
 *  PUT /api/v1/admin/trading-halt?halted=true            전체 차단
 *  PUT /api/v1/admin/trading-halt?stockCode=005930&halted=true  종목 차단 (halted=false 로 해제)
 */
@RestController
@RequestMapping("/api/v1/admin/trading-halt")
@RequiredArgsConstructor
public class TradingHaltAdminController {

    private final TradingHaltAdminService tradingHaltAdminService;

    @PutMapping
    public ResponseEntity<Map<String, Object>> setHalted(
            @RequestParam(required = false) String stockCode,
            @RequestParam boolean halted) {
        if (stockCode != null) {
            TradingHaltAdminService.requireStockCode(stockCode);
        }
        tradingHaltAdminService.setHalted(stockCode, halted);
        return ResponseEntity.ok(Map.of("stockCode", stockCode == null ? "ALL" : stockCode, "halted", halted));
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> get(
            @RequestParam(required = false) String stockCode) {
        if (stockCode == null) {
            return ResponseEntity.ok(Map.of("stockCode", "ALL", "halted", tradingHaltAdminService.isAllHalted()));
        }
        TradingHaltAdminService.requireStockCode(stockCode);
        return ResponseEntity.ok(Map.of("stockCode", stockCode, "status", tradingHaltAdminService.status(stockCode).name()));
    }
}
