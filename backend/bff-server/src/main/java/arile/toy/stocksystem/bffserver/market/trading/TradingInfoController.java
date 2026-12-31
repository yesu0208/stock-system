package arile.toy.stocksystem.bffserver.market.trading;

import arile.toy.stocksystem.bffserver.market.halt.TradingHaltAdminService;
import arile.toy.stocksystem.bffserver.sharding.StockGroupRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 화면용 종목 거래 상태
 *  GET /api/v1/trading/status/{stockCode}   주문을 받는 종목인지 + NORMAL / VI(변동성 완화장치 진행 중) / HALTED(거래 중단)
 * 종목 코드 형식 검사는 직접 (전역 예외 처리기가 메서드 검증 예외를 500 으로 바꾸지 않도록 400 ClientErrorException)
 */
@RestController
@RequestMapping("/api/v1/trading")
@RequiredArgsConstructor
public class TradingInfoController {

    private final StockGroupRegistry stockGroupRegistry;
    private final TradingHaltAdminService tradingHaltAdminService;

    @GetMapping("/status/{stockCode}")
    public ResponseEntity<Map<String, Object>> status(@PathVariable String stockCode) {
        TradingHaltAdminService.requireStockCode(stockCode);
        return ResponseEntity.ok(Map.of(
                "stockCode", stockCode,
                "tradable", stockGroupRegistry.isTradable(stockCode),
                "status", tradingHaltAdminService.status(stockCode).name()));
    }
}
