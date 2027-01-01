package arile.toy.stocksystem.accountserver.leverage.service;

import arile.toy.stocksystem.accountserver.common.tx.AfterCommit;
import arile.toy.stocksystem.accountserver.leverage.dto.MarginStatus;
import arile.toy.stocksystem.accountserver.leverage.entity.LeverageLiquidationEntity;
import arile.toy.stocksystem.accountserver.leverage.entity.LeveragePositionEntity;
import arile.toy.stocksystem.accountserver.leverage.event.LiquidationExecutedEvent;
import arile.toy.stocksystem.accountserver.leverage.event.publisher.LiquidationEventPublisher;
import arile.toy.stocksystem.accountserver.leverage.repository.LeverageLiquidationRepository;
import arile.toy.stocksystem.accountserver.leverage.repository.LeveragePositionRepository;
import arile.toy.stocksystem.accountserver.stockprice.repository.StockSummaryRedisRepository;
import arile.toy.stocksystem.accountserver.trade.AppliedTradeKey;
import arile.toy.stocksystem.accountserver.trade.service.TradeCostCalculator;
import arile.toy.stocksystem.accountserver.useraccount.dto.AccountStatus;
import arile.toy.stocksystem.accountserver.useraccount.entity.UserAccountEntity;
import arile.toy.stocksystem.accountserver.useraccount.event.publisher.AccountUpdateEventPublisher;
import arile.toy.stocksystem.accountserver.useraccount.repository.AccountBalanceCommand;
import arile.toy.stocksystem.accountserver.useraccount.repository.UserAccountRedisRepository;
import arile.toy.stocksystem.accountserver.useraccount.repository.UserAccountRepository;
import arile.toy.stocksystem.accountserver.ledger.entity.LedgerRefType;
import arile.toy.stocksystem.accountserver.ledger.service.CashLedgerRecorder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

/**
 * 레버리지 포지션 1건 청산 실행기.
 * LeverageLiquidationService의 배치 루프에서 호출되며, 포지션마다 개별 트랜잭션으로 실행된다.
 * (같은 클래스 내부 호출은 Spring 프록시를 거치지 않아 @Transactional이 적용되지 않으므로 별도 빈으로 분리)
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class LeverageLiquidationExecutor {

    private final LeveragePositionRepository leveragePositionRepository;
    private final LeverageLiquidationRepository leverageLiquidationRepository;
    private final UserAccountRepository userAccountRepository;
    private final StockSummaryRedisRepository stockSummaryRedisRepository;
    private final UserAccountRedisRepository userAccountRedisRepository;
    private final LeveragePositionRedisSyncer redisSyncer;
    private final AccountMarginStatusSyncer accountMarginStatusSyncer;
    private final LiquidationEventPublisher liquidationEventPublisher;
    private final AccountUpdateEventPublisher accountUpdateEventPublisher;
    private final AccountBalanceCommand accountBalanceCommand;
    private final TradeCostCalculator tradeCostCalculator;   // 청산 매도 수수료·세금
    private final CashLedgerRecorder cashLedgerRecorder;     // 현금 원장

    /**
     * 포지션 하나를 청산한다. 계좌 락과 포지션 락을 함께 잡기 위해 트랜잭션을 개별 분리했다
     * (배치 전체를 하나의 트랜잭션으로 묶으면 한 유저의 락이 배치 전체를 지연시킬 수 있음).
     *
     * @return 부족분(shortfall)이 발생했는지 여부
     */
    @Transactional
    public boolean liquidateOnePosition(Long positionId) {

        LeveragePositionEntity position = leveragePositionRepository.findByIdForUpdate(positionId)
                .orElseThrow(() -> new IllegalStateException("Leverage position not found. id=" + positionId));

        if (position.getMarginStatus() != MarginStatus.LIQUIDATION_PENDING) {
            // 배치 실행 사이 동시성 이슈로 이미 처리되었거나 상태가 바뀐 경우 — 안전하게 스킵
            return false;
        }

        Long settlementPrice = resolveCurrentPrice(position.getStockCode());
        if (settlementPrice == null) {
            // 가격을 못 구하면 이번 배치에서는 청산을 건너뛴다. 다음 배치(다음 거래일)에 재시도된다.
            log.error("[Liquidation] No price available. Deferring to next batch. username={}, stockCode={}",
                    position.getUsername(), position.getStockCode());
            return false;
        }

        int quantity = position.getQuantity();
        long proceeds = quantity * settlementPrice;
        long loanAmount = position.getLoanAmount();

        // 강제 청산도 시장에서 파는 것이므로 일반 매도와 같이 수수료·거래세를 뺀다
        long fee = tradeCostCalculator.calculateFee(proceeds);
        long tax = tradeCostCalculator.calculateTax(proceeds);

        long netAfterRepay = proceeds - loanAmount - fee - tax;
        long shortfall = netAfterRepay < 0 ? -netAfterRepay : 0L;

        UserAccountEntity account = userAccountRepository.findByUsernameForUpdate(position.getUsername())
                .orElseThrow(() -> new IllegalArgumentException("Account not found. username=" + position.getUsername()));

        // 원장: (청산 대금 − 대출 상환)(±)·수수료(−)·세금(−)
        cashLedgerRecorder.entries(position.getUsername(), account.getBalance(),
                        "liquidation:" + position.getLeveragePositionId())
                .add(LedgerRefType.LIQUIDATION, proceeds - loanAmount)
                .add(LedgerRefType.FEE, -fee)
                .add(LedgerRefType.TAX, -tax)
                .save();

        account.setBalance(account.getBalance() + netAfterRepay);

        // NEGATIVE 전환 기준은 "이 포지션의 shortfall 발생 여부"가 아니라 "청산 반영 후 계좌 전체 잔고"여야 한다.
        // shortfall > 0이어도 다른 현금이 충분하면 계좌 전체는 플러스일 수 있고, 그 경우 NEGATIVE로 전환하면 안 된다.
        boolean wasNormal = account.getAccountStatus() == AccountStatus.NORMAL;
        if (account.getBalance() < 0 && wasNormal) {
            account.changeAccountStatus(AccountStatus.NEGATIVE, LocalDate.now());
            userAccountRedisRepository.saveAccountStatus(position.getUsername(), AccountStatus.NEGATIVE.name());
            log.warn("[Liquidation] Account converted to NEGATIVE. username={}, balanceAfter={}",
                    position.getUsername(), account.getBalance());
        }

        userAccountRepository.save(account);

        leverageLiquidationRepository.save(
                LeverageLiquidationEntity.of(
                        position.getUsername(), position.getStockCode(), position.getLeverageRatio(),
                        quantity, settlementPrice, proceeds, loanAmount, shortfall)
        );

        String username = position.getUsername();
        String stockCode = position.getStockCode();
        var leverageRatio = position.getLeverageRatio();

        leveragePositionRepository.delete(position);
        redisSyncer.remove(username, stockCode, leverageRatio);
        accountMarginStatusSyncer.resync(username);

        // Redis availableCash에도 netAfterRepay를 반영해야 한다 (아래 별도로 짚음)
        // 반영 표시 키로 재시도 이중 반영 방지 (포지션 ID 기준 한 번만)
        boolean credited = accountBalanceCommand.creditAvailableCash(username, netAfterRepay,
                AppliedTradeKey.ofOperation("liquidation", String.valueOf(positionId)));
        if (!credited) {
            log.error("Redis availableCash credit failed for liquidation. username={}, stockCode={}, netAfterRepay={}",
                    username, stockCode, netAfterRepay);
            throw new IllegalStateException(
                    "Redis liquidation credit failed. username=%s, stockCode=%s".formatted(username, stockCode));
        }

        // 커밋된 뒤에만 알림: 청산 결과 알림 + 바뀐 잔고·포지션을 화면에 다시 보내게 함
        LiquidationExecutedEvent event =
                LiquidationExecutedEvent.of(username, stockCode, leverageRatio, quantity, settlementPrice, shortfall);
        AfterCommit.run("liquidation notify username=" + username, () -> {
            liquidationEventPublisher.publish(event);
            accountUpdateEventPublisher.publish(username);
        });

        log.warn("[Liquidation] executed. username={}, stockCode={}, leverageRatio={}, quantity={}, " +
                        "settlementPrice={}, proceeds={}, repaidLoan={}, fee={}, tax={}, shortfall={}, balanceAfter={}",
                username, stockCode, leverageRatio, quantity, settlementPrice, proceeds, loanAmount, fee, tax, shortfall,
                account.getBalance());

        return shortfall > 0;
    }

    private Long resolveCurrentPrice(String stockCode) {
        var summary = stockSummaryRedisRepository.findByStockCode(stockCode);
        if (summary == null || summary.curPrice() == null) {
            return null;
        }
        return summary.curPrice().longValue();
    }
}
