package arile.toy.stocksystem.accountserver.useraccount.controller;

import arile.toy.stocksystem.accountserver.leverage.dto.LeverageRatio;
import arile.toy.stocksystem.accountserver.leverage.service.LeveragePositionApplyService;
import arile.toy.stocksystem.accountserver.useraccount.dto.*;
import arile.toy.stocksystem.accountserver.useraccount.event.publisher.AccountUpdateEventPublisher;
import arile.toy.stocksystem.accountserver.useraccount.repository.AccountBalanceCommand;
import arile.toy.stocksystem.accountserver.useraccount.service.AccountStatusGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/accounts")
@RequiredArgsConstructor
public class AccountBalanceController {

    private final AccountBalanceCommand accountBalanceCommand;
    private final AccountUpdateEventPublisher accountUpdateEventPublisher;
    private final LeveragePositionApplyService leveragePositionApplyService;
    private final AccountStatusGuard accountStatusGuard;

    @PostMapping("/{username}/reserve-cash")
    public BalanceCommandResponse reserveCash(
            @PathVariable String username,
            @RequestBody ReserveCashRequest request
    ) {
        // 같은 requestId 로 이미 처리했으면 그 결과를 그대로 (재시도 응답)
        Boolean previous = accountBalanceCommand.findRequestResult(request.requestId());
        if (previous != null) {
            return BalanceCommandResponse.of(previous);
        }

        if (!accountStatusGuard.allowBuy(username)) {
            return BalanceCommandResponse.of(false);
        }

        // requestId 를 넘겨 같은 요청은 한 번만 예약
        boolean success = accountBalanceCommand.reserveCash(username, request.amount(), request.requestId());
        publishIfSuccess(username, success);
        return BalanceCommandResponse.of(success);
    }

    @PostMapping("/{username}/refund-cash")
    public BalanceCommandResponse refundCash(
            @PathVariable String username,
            @RequestBody ReserveCashRequest request
    ) {
        // requestId 를 넘겨 같은 환불은 한 번만, 예약 시각이 마지막 정산 이전이면 잔고를 건드리지 않음
        boolean success = accountBalanceCommand.refundReservedCash(
                username, request.amount(), request.requestId(), request.reservedAt());
        publishIfSuccess(username, success);
        return BalanceCommandResponse.of(success);
    }

    @PostMapping("/{username}/reserve-stock")
    public BalanceCommandResponse reserveStock(
            @PathVariable String username,
            @RequestBody ReserveStockRequest request
    ) {
        Boolean previous = accountBalanceCommand.findRequestResult(request.requestId());
        if (previous != null) {
            return BalanceCommandResponse.of(previous);
        }

        if (!accountStatusGuard.allowSell(username)) {
            return BalanceCommandResponse.of(false);
        }

        boolean success = accountBalanceCommand.reserveStock(
                username, request.stockCode(), request.quantity(), request.requestId());
        publishIfSuccess(username, success);
        return BalanceCommandResponse.of(success);
    }

    @PostMapping("/{username}/refund-stock")
    public BalanceCommandResponse refundStock(
            @PathVariable String username,
            @RequestBody RefundStockRequest request
    ) {
        boolean success = accountBalanceCommand.refundReservedStock(
                username, request.stockCode(), request.quantity(), request.requestId(), request.reservedAt());
        publishIfSuccess(username, success);
        return BalanceCommandResponse.of(success);
    }

    @PostMapping("/{username}/reserve-leverage-stock")
    public BalanceCommandResponse reserveLeverageStock(
            @PathVariable String username,
            @RequestBody ReserveLeverageStockRequest request
    ) {
        // 같은 requestId 로 이미 처리했으면 그 결과를 그대로 (현금·현물과 같은 순서)
        Boolean previous = leveragePositionApplyService.findRequestResult(request.requestId());
        if (previous != null) {
            return BalanceCommandResponse.of(previous);
        }

        if (!accountStatusGuard.allowSell(username)) {
            return BalanceCommandResponse.of(false);
        }

        boolean success = leveragePositionApplyService.reserveLeverageStock(
                username, request.stockCode(), LeverageRatio.valueOf(request.leverageRatio()), request.quantity(),
                request.requestId());
        publishIfSuccess(username, success);
        return BalanceCommandResponse.of(success);
    }

    @PostMapping("/{username}/refund-leverage-stock")
    public BalanceCommandResponse refundLeverageStock(
            @PathVariable String username,
            @RequestBody ReserveLeverageStockRequest request
    ) {
        boolean success = leveragePositionApplyService.refundReservedLeverageStock(
                username, request.stockCode(), LeverageRatio.valueOf(request.leverageRatio()), request.quantity(),
                request.requestId(), request.reservedAt());
        publishIfSuccess(username, success);
        return BalanceCommandResponse.of(success);
    }

    /**
     * 결과를 모르는 예약 무효화.
     * stock-server 가 예약 요청의 응답을 끝내 받지 못했을 때 outbox 로 보낸다.
     * 예약됐으면 되돌리고, 아직 처리 전이면 그 requestId 의 예약이 나중에 도착해도 실패하도록 고정한다.
     */
    @PostMapping("/{username}/void-reservation")
    public BalanceCommandResponse voidReservation(
            @PathVariable String username,
            @RequestBody VoidReservationRequest request
    ) {
        boolean success = switch (request.type()) {
            case CASH -> accountBalanceCommand.voidCashReservation(
                    username, request.amountOrZero(), request.requestId(), request.reservedAt());
            case STOCK -> accountBalanceCommand.voidStockReservation(
                    username, request.stockCode(), request.quantityOrZero(), request.requestId(), request.reservedAt());
            case LEVERAGE_STOCK -> leveragePositionApplyService.voidLeverageStockReservation(
                    username, request.stockCode(), LeverageRatio.valueOf(request.leverageRatio()), request.quantityOrZero(),
                    request.requestId(), request.reservedAt());
        };
        publishIfSuccess(username, success);
        return BalanceCommandResponse.of(success);
    }

    private void publishIfSuccess(String username, boolean success) {
        if (success) {
            accountUpdateEventPublisher.publish(username);
        }
    }
}
