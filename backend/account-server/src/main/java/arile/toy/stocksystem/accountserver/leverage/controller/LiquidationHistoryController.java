package arile.toy.stocksystem.accountserver.leverage.controller;

import arile.toy.stocksystem.accountserver.leverage.dto.LiquidationHistoryResponse;
import arile.toy.stocksystem.accountserver.leverage.service.LiquidationHistoryQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/leverage")
@RequiredArgsConstructor
public class LiquidationHistoryController {

    private final LiquidationHistoryQueryService liquidationHistoryQueryService;

    // 강제 청산(반대매매) 내역, 최신순
    @GetMapping("/{username}/liquidations")
    public LiquidationHistoryResponse getLiquidations(
            @PathVariable String username,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return liquidationHistoryQueryService.getHistory(username, page, size);
    }
}
