package arile.toy.stocksystem.accountserver.useraccount.controller;

import arile.toy.stocksystem.accountserver.batch.entity.BatchStep;
import arile.toy.stocksystem.accountserver.batch.service.BatchRunService;
import arile.toy.stocksystem.accountserver.leverage.service.LeveragePositionSettleService;
import arile.toy.stocksystem.accountserver.trade.event.subscriber.TradeStreamDrainWaiter;
import arile.toy.stocksystem.accountserver.useraccount.dto.SettleAccountsRequest;
import arile.toy.stocksystem.accountserver.useraccount.service.UserAccountService;
import arile.toy.stocksystem.accountserver.userstock.service.UserStockService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

@RestController
@RequestMapping("/internal/accounts")
@RequiredArgsConstructor
public class AccountSettleController {

    private final UserAccountService userAccountService;
    private final UserStockService userStockService;
    private final LeveragePositionSettleService leveragePositionSettleService;
    private final TradeStreamDrainWaiter tradeStreamDrainWaiter;

    // 전체 정산이 끝나면 오늘 SETTLE 완료 기록 → 레버리지 이자·등급 배치가 그 뒤에 실행 (WebMvc 슬라이스에서는 없음)
    private BatchRunService batchRunService;

    @Autowired(required = false)
    public void setBatchRunService(BatchRunService batchRunService) {
        this.batchRunService = batchRunService;
    }

    /** 정산 전 체결 반영 스트림 소진을 기다리는 최대 시간 */
    static final Duration DRAIN_TIMEOUT = Duration.ofSeconds(60);

    @PostMapping("/settle")
    public ResponseEntity<Void> settle(@RequestBody SettleAccountsRequest request) {
        // 아직 반영 안 된 체결이 있는 채로 DB 기준 정산을 하면 Redis 가 그 체결만큼 어긋남 → 먼저 소진 대기
        tradeStreamDrainWaiter.awaitDrained(DRAIN_TIMEOUT);
        userAccountService.settleAccounts(request.usernames());
        userStockService.settleStocks(request.usernames());
        leveragePositionSettleService.settleLeveragePositions(request.usernames());
        return ResponseEntity.ok().build();
    }

    @PostMapping("/settle-all")
    public ResponseEntity<Void> settleAll() {
        tradeStreamDrainWaiter.awaitDrained(DRAIN_TIMEOUT);
        userAccountService.settleAllAccounts();
        userStockService.settleAllStocks();
        leveragePositionSettleService.settleAllLeveragePositions();
        if (batchRunService != null) {
            batchRunService.markDone(batchRunService.today(), BatchStep.SETTLE);
        }
        return ResponseEntity.ok().build();
    }
}
