package arile.toy.stocksystem.accountserver.leverage.service;

import arile.toy.stocksystem.accountserver.leverage.dto.LeverageRatio;
import arile.toy.stocksystem.accountserver.leverage.dto.MarginStatus;
import arile.toy.stocksystem.accountserver.leverage.entity.LeveragePositionEntity;
import arile.toy.stocksystem.accountserver.leverage.repository.LeveragePositionRepository;
import arile.toy.stocksystem.accountserver.trade.AppliedTradeKey;
import arile.toy.stocksystem.accountserver.trade.event.TradeExecutedEvent;
import arile.toy.stocksystem.accountserver.trade.service.TradeCostCalculator;
import arile.toy.stocksystem.accountserver.useraccount.dto.AccountStatus;
import arile.toy.stocksystem.accountserver.useraccount.entity.ProcessedRequestEntity;
import arile.toy.stocksystem.accountserver.useraccount.entity.UserAccountEntity;
import arile.toy.stocksystem.accountserver.useraccount.repository.AccountBalanceCommand;
import arile.toy.stocksystem.accountserver.useraccount.repository.ProcessedRequestRepository;
import arile.toy.stocksystem.accountserver.useraccount.repository.UserAccountRedisRepository;
import arile.toy.stocksystem.accountserver.useraccount.repository.UserAccountRepository;
import arile.toy.stocksystem.accountserver.ledger.entity.LedgerRefType;
import arile.toy.stocksystem.accountserver.ledger.service.CashLedgerRecorder;
import arile.toy.stocksystem.accountserver.trade.dto.TradeSettlement;
import arile.toy.stocksystem.accountserver.trade.service.TradeExecutionApplyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Optional;

@Service
@RequiredArgsConstructor
@Slf4j
public class LeveragePositionApplyService {

    private final UserAccountRepository userAccountRepository;
    private final LeveragePositionRepository leveragePositionRepository;
    private final LeveragePositionRedisSyncer redisSyncer;
    private final AccountMarginStatusSyncer accountMarginStatusSyncer;
    private final AccountBalanceCommand accountBalanceCommand;
    private final TradeCostCalculator tradeCostCalculator;
    private final UserAccountRedisRepository userAccountRedisRepository;   // NEGATIVE 상태 동기화
    private final ProcessedRequestRepository processedRequestRepository;   // 요청 결과 기록
    private final CashLedgerRecorder cashLedgerRecorder;                   // 현금 원장

    /**
     * 레버리지 매수 체결 반영.
     * 계좌에서는 "개시증거금"만 차감한다 (매수금액 전체가 아님 — 나머지는 대출금으로 처리).
     * 매수 주문 시 이미 reserveCash로 증거금만 예약되어 있었으므로, 여기서는 그 예약분을 실제 확정 차감한다.
     */
    @Transactional
    public TradeSettlement applyLeverageBuy(TradeExecutedEvent event, LeverageRatio leverageRatio) {

        int executable = event.tradeQuantity();
        long tradeAmount = (long) event.tradePrice() * executable;

        // 재계산(calculateMarginDeposit) 대신, stock-server가 OrderEntity의
        // remainingReservedMargin에서 정확히 비례 배분해 보낸 값을 그대로 사용
        long orderMarginAmount = event.reservedMarginConsumed() != null ? event.reservedMarginConsumed() : 0L;
        long tradeMarginAmount = leverageRatio.calculateMarginDeposit(tradeAmount);
        long marginRefund = orderMarginAmount - tradeMarginAmount;

        // 재계산(tradeCostCalculator.calculateFee) 대신, stock-server가 OrderEntity의
        // remainingReservedFee에서 정확히 비례 배분해 보낸 값을 그대로 사용
        long orderAmount = (long) event.orderPrice() * executable;
        long feeReserved = event.reservedFeeConsumed() != null ? event.reservedFeeConsumed() : 0L;
        long feeActual = tradeCostCalculator.calculateFee(tradeAmount);
        long feeRefund = feeReserved - feeActual;

        UserAccountEntity account = userAccountRepository
                .findByUsernameForUpdate(event.username())
                .orElseThrow(() -> new IllegalArgumentException("Account not found"));

        if (account.getBalance() < tradeMarginAmount + feeActual) {
            throw new IllegalStateException(
                    "DB/Redis balance inconsistency detected during leverage trade apply.");
        }

        // 원장: 증거금(−)·수수료(−) (대출금은 계좌 현금이 아니므로 남기지 않음)
        cashLedgerRecorder.entries(event.username(), account.getBalance(), TradeExecutionApplyService.ledgerRefId(event))
                .add(LedgerRefType.TRADE, -tradeMarginAmount)
                .add(LedgerRefType.FEE, -feeActual)
                .save();

        account.setBalance(account.getBalance() - tradeMarginAmount - feeActual);
        userAccountRepository.save(account);

        LeveragePositionEntity position = leveragePositionRepository
                .findByUsernameAndStockCodeAndLeverageRatioForUpdate(event.username(), event.stockCode(), leverageRatio)
                .orElseGet(() -> LeveragePositionEntity.of(event.username(), event.stockCode(), leverageRatio, 0, 0L, 0L));

        long additionalLoanAmount = leverageRatio.calculateLoanAmount(tradeAmount);
        position.addPurchase(executable, tradeAmount, tradeAmount + feeActual, additionalLoanAmount);
        leveragePositionRepository.save(position);

        redisSyncer.sync(position);

        // 해제할 예약분에 feeReserved 포함, 환급할 차액에 feeRefund 포함
        // 반영 표시 키로 재시도 이중 반영 방지
        boolean settled = accountBalanceCommand.settleLeverageBuy(
                event.username(), orderMarginAmount + feeReserved, marginRefund + feeRefund,
                AppliedTradeKey.ofTrade(event.stockCode(), event.tradeId()));
        if (!settled) {
            log.error("Redis reservedCash settlement failed for leverage buy. username={}, stockCode={}, orderMarginAmount={}",
                    event.username(), event.stockCode(), orderMarginAmount);
            throw new IllegalStateException(
                    "Redis leverage buy settlement failed. username=%s, stockCode=%s"
                            .formatted(event.username(), event.stockCode()));
        }

        log.info("Leverage buy applied. username={}, stockCode={}, leverageRatio={}, tradeAmount={}, marginCharged={}, feeCharged={}",
                event.username(), event.stockCode(), leverageRatio, tradeAmount, tradeMarginAmount, feeActual);
        return TradeSettlement.buy(tradeAmount, feeActual);
    }

    /**
     * 레버리지 매도 체결 반영.
     * 매도 대금에서 대출금 비례 상환분을 먼저 차감하고, 나머지(순수익)만 계좌 현금으로 반환한다.
     */
    @Transactional
    public TradeSettlement applyLeverageSell(TradeExecutedEvent event, LeverageRatio leverageRatio) {

        int executable = event.tradeQuantity();
        long tradeAmount = (long) event.tradePrice() * executable; // 매도 대금

        // 수수료+거래세, 레버리지도 매도금액 전체(포지션 전체 크기) 기준으로 동일 적용
        long fee = tradeCostCalculator.calculateFee(tradeAmount);
        long tax = tradeCostCalculator.calculateTax(tradeAmount);
        long totalCost = fee + tax;

        UserAccountEntity account = userAccountRepository
                .findByUsernameForUpdate(event.username())
                .orElseThrow(() -> new IllegalArgumentException("Account not found"));

        LeveragePositionEntity position = leveragePositionRepository
                .findByUsernameAndStockCodeAndLeverageRatioForUpdate(event.username(), event.stockCode(), leverageRatio)
                .orElseThrow(() -> new IllegalStateException("Leverage position not found."));

        if (position.getQuantity() < executable) {
            throw new IllegalStateException(
                    "DB/Redis leverage position quantity inconsistency detected during trade apply.");
        }

        boolean isFullLiquidation = position.getQuantity() == executable;

        long costBefore = position.getCostAmount();   // 실현손익 계산용
        long repaidLoanAmount = position.reduceBySell(executable);
        long soldCostAmount = costBefore - position.getCostAmount();
        if (isFullLiquidation) {
            repaidLoanAmount += position.getLoanAmount();
            position.setLoanAmount(0L);
        }

        // 매도 대금 중 대출 상환분을 제외한 나머지가 유저에게 귀속되는 순수익
        long netProceeds = tradeAmount - repaidLoanAmount - totalCost; // 수수료+세금도 차감

        // 원장: (대금 − 상환 대출금)(+)·수수료(−)·세금(−)
        cashLedgerRecorder.entries(event.username(), account.getBalance(), TradeExecutionApplyService.ledgerRefId(event))
                .add(LedgerRefType.TRADE, tradeAmount - repaidLoanAmount)
                .add(LedgerRefType.FEE, -fee)
                .add(LedgerRefType.TAX, -tax)
                .save();

        account.setBalance(account.getBalance() + netProceeds);

        // 손실이 증거금을 넘어 잔액이 음수가 되면 NEGATIVE 로 전환
        // (강제 청산·이자 청구와 같은 규칙. NORMAL 로 남으면 음수 정리 배치가 NEGATIVE 계좌만 조회해서 영구히 방치됨)
        if (account.getBalance() < 0 && account.getAccountStatus() == AccountStatus.NORMAL) {
            account.changeAccountStatus(AccountStatus.NEGATIVE, LocalDate.now());
            userAccountRedisRepository.saveAccountStatus(event.username(), AccountStatus.NEGATIVE.name());
            log.warn("Account converted to NEGATIVE after leverage sell. username={}, balanceAfter={}",
                    event.username(), account.getBalance());
        }

        userAccountRepository.save(account);

        if (position.isEmpty()) {
            leveragePositionRepository.delete(position);
            redisSyncer.remove(event.username(), event.stockCode(), leverageRatio);
            accountMarginStatusSyncer.resync(event.username());
        } else {
            leveragePositionRepository.save(position);
            redisSyncer.sync(position);
        }

        // 반영 표시 키로 재시도 이중 반영 방지
        boolean credited = accountBalanceCommand.creditAvailableCash(event.username(), netProceeds,
                AppliedTradeKey.ofTrade(event.stockCode(), event.tradeId()));
        if (!credited) {
            log.error("Redis availableCash credit failed for leverage sell. username={}, stockCode={}, netProceeds={}",
                    event.username(), event.stockCode(), netProceeds);
            throw new IllegalStateException(
                    "Redis leverage sell credit failed. username=%s, stockCode=%s"
                            .formatted(event.username(), event.stockCode()));
        }

        log.info("Leverage sell applied. username={}, stockCode={}, leverageRatio={}, tradeAmount={}, " +
                        "repaidLoan={}, feeAndTax={}, netProceeds={}, positionRemaining={}",
                event.username(), event.stockCode(), leverageRatio, tradeAmount, repaidLoanAmount, totalCost, netProceeds,
                position.getQuantity());
        return TradeSettlement.sell(tradeAmount, fee, tax, soldCostAmount);
    }

    /** 매도 주문 접수 시 availableQuantity만 선차감 (체결 전 예약) — reserveLeverageStock에서 호출 */
    @Transactional
    public boolean reserveLeverageStock(String username, String stockCode, LeverageRatio leverageRatio, int quantity) {

        LeveragePositionEntity position = leveragePositionRepository
                .findByUsernameAndStockCodeAndLeverageRatioForUpdate(username, stockCode, leverageRatio)
                .orElse(null);

        return reserveLocked(position, quantity);
    }

    @Transactional
    public boolean refundReservedLeverageStock(String username, String stockCode, LeverageRatio leverageRatio, int quantity) {

        LeveragePositionEntity position = leveragePositionRepository
                .findByUsernameAndStockCodeAndLeverageRatioForUpdate(username, stockCode, leverageRatio)
                .orElse(null);

        return refundLocked(position, quantity);
    }

    /**
     * 레버리지 수량 예약 요청의 이전 처리 결과 (처음 온 요청이면 null).
     * 컨트롤러가 계좌 상태 검사보다 먼저 확인 → 이미 예약된 요청의 재시도가 '상태 변경'으로 거절되어 예약이 새는 일 방지
     */
    @Transactional(readOnly = true)
    public Boolean findRequestResult(String requestId) {
        if (requestId == null) {
            return null;
        }
        return processedRequestRepository.findById(requestId)
                .map(ProcessedRequestEntity::isResult)
                .orElse(null);
    }

    /**
     * requestId 멱등 버전.
     * 포지션 행을 먼저 잠근(FOR UPDATE) 뒤 결과 기록을 확인해야 같은 요청이 동시에 와도 직렬화되어 한 번만 반영된다.
     */
    @Transactional
    public boolean reserveLeverageStock(String username, String stockCode, LeverageRatio leverageRatio, int quantity,
                                        String requestId) {
        if (requestId == null) {
            return reserveLeverageStock(username, stockCode, leverageRatio, quantity);
        }

        LeveragePositionEntity position = leveragePositionRepository
                .findByUsernameAndStockCodeAndLeverageRatioForUpdate(username, stockCode, leverageRatio)
                .orElse(null);

        Optional<ProcessedRequestEntity> previous = processedRequestRepository.findById(requestId);
        if (previous.isPresent()) {
            return previous.get().isResult();
        }

        boolean result = reserveLocked(position, quantity);
        processedRequestRepository.save(ProcessedRequestEntity.of(requestId, result));
        return result;
    }

    /** requestId 멱등 버전 */
    @Transactional
    public boolean refundReservedLeverageStock(String username, String stockCode, LeverageRatio leverageRatio, int quantity,
                                               String requestId) {
        return refundReservedLeverageStock(username, stockCode, leverageRatio, quantity, requestId, null);
    }

    /**
     * 예약 시각(reservedAtMillis)이 마지막 정산 이전이면 정산이 이미 매도 가능 수량을 되돌렸으므로
     * 수량은 건드리지 않고 처리 완료로 기록 (오늘 새로 잡힌 매도 예약이 풀리지 않게)
     */
    @Transactional
    public boolean refundReservedLeverageStock(String username, String stockCode, LeverageRatio leverageRatio, int quantity,
                                               String requestId, Long reservedAtMillis) {
        if (requestId == null) {
            return refundReservedLeverageStock(username, stockCode, leverageRatio, quantity);
        }

        LeveragePositionEntity position = leveragePositionRepository
                .findByUsernameAndStockCodeAndLeverageRatioForUpdate(username, stockCode, leverageRatio)
                .orElse(null);

        Optional<ProcessedRequestEntity> previous = processedRequestRepository.findById(requestId);
        if (previous.isPresent()) {
            return previous.get().isResult();
        }

        boolean result = isReservedBeforeSettlement(username, reservedAtMillis) || refundLocked(position, quantity);
        processedRequestRepository.save(ProcessedRequestEntity.of(requestId, result));
        return result;
    }

    /**
     * 결과를 모르는 레버리지 수량 예약 무효화.
     * 예약됐으면 되돌리고, 아직 처리 전이면 실패 결과를 먼저 기록해 늦게 도착한 예약이 실패하게 한다.
     */
    @Transactional
    public boolean voidLeverageStockReservation(String username, String stockCode, LeverageRatio leverageRatio, int quantity,
                                                String requestId) {
        return voidLeverageStockReservation(username, stockCode, leverageRatio, quantity, requestId, null);
    }

    @Transactional
    public boolean voidLeverageStockReservation(String username, String stockCode, LeverageRatio leverageRatio, int quantity,
                                                String requestId, Long reservedAtMillis) {

        LeveragePositionEntity position = leveragePositionRepository
                .findByUsernameAndStockCodeAndLeverageRatioForUpdate(username, stockCode, leverageRatio)
                .orElse(null);

        String voidKey = requestId + ":void";
        if (processedRequestRepository.existsById(voidKey)) {
            return true;
        }

        Optional<ProcessedRequestEntity> previous = processedRequestRepository.findById(requestId);
        if (previous.isEmpty()) {
            processedRequestRepository.save(ProcessedRequestEntity.of(requestId, false));
        } else if (previous.get().isResult()) {
            // 정산 이전 예약이면 정산이 이미 되돌렸으므로 수량은 그대로
            if (!isReservedBeforeSettlement(username, reservedAtMillis)) {
                refundLocked(position, quantity);
            }
            previous.get().markVoided();   // 같은 requestId 로 다시 예약을 요청해도 실패하도록
        }

        processedRequestRepository.save(ProcessedRequestEntity.of(voidKey, true));
        return true;
    }

    /** 예약 시각이 계좌의 마지막 정산 시각 이하인지 (현금·현물 Lua 와 같은 규칙) */
    private boolean isReservedBeforeSettlement(String username, Long reservedAtMillis) {
        if (reservedAtMillis == null) {
            return false;
        }
        Long settledAt = userAccountRedisRepository.getSettledAt(username);
        if (settledAt == null || reservedAtMillis > settledAt) {
            return false;
        }
        log.info("Leverage refund for a reservation before settlement ignored. username={}, reservedAt={}, settledAt={}",
                username, reservedAtMillis, settledAt);
        return true;
    }

    // 예약·환불 본문을 잠근 포지션 기준 메서드로 분리 (멱등 버전과 공용)
    private boolean reserveLocked(LeveragePositionEntity position, int quantity) {

        // 0 이하 수량은 차감이 아니라 늘리는 결과가 되므로 받지 않음
        if (position == null || quantity <= 0 || position.getAvailableQuantity() < quantity) {
            return false;
        }

        // 청산 확정 포지션은 유저 매도 불가
        if (position.getMarginStatus() == MarginStatus.LIQUIDATION_PENDING) {
            return false;
        }

        position.setAvailableQuantity(position.getAvailableQuantity() - quantity);
        leveragePositionRepository.save(position);

        redisSyncer.sync(position);
        return true;
    }

    private boolean refundLocked(LeveragePositionEntity position, int quantity) {

        if (position == null || quantity <= 0) {
            return false;
        }

        // 매도 가능 수량이 보유 수량을 넘지 않게 보정 (장 마감 정산 뒤 늦게 도착한 환불 대비)
        // long 으로 더해 아주 큰 수량이 와도 int 범위를 넘쳐 음수가 되지 않게 함
        long restored = (long) position.getAvailableQuantity() + quantity;
        position.setAvailableQuantity((int) Math.min(restored, position.getQuantity()));
        leveragePositionRepository.save(position);

        redisSyncer.sync(position);
        return true;
    }
}
