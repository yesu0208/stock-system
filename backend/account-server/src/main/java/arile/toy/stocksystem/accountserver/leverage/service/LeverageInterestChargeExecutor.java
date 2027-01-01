package arile.toy.stocksystem.accountserver.leverage.service;

import arile.toy.stocksystem.accountserver.common.tx.AfterCommit;
import arile.toy.stocksystem.accountserver.leverage.entity.LeveragePositionEntity;
import arile.toy.stocksystem.accountserver.leverage.repository.LeveragePositionRepository;
import arile.toy.stocksystem.accountserver.trade.AppliedTradeKey;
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
 * 레버리지 포지션 1건의 이자 청구 실행기.
 * LeverageInterestService의 배치 루프에서 호출되며, 포지션마다 개별 트랜잭션으로 실행
 * (같은 클래스 내부 호출은 Spring 프록시를 거치지 않아 @Transactional이 적용되지 않으므로 별도 빈으로 분리)
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class LeverageInterestChargeExecutor {

    private final LeveragePositionRepository leveragePositionRepository;
    private final UserAccountRepository userAccountRepository;
    private final UserAccountRedisRepository userAccountRedisRepository;
    private final AccountBalanceCommand accountBalanceCommand;
    private final CashLedgerRecorder cashLedgerRecorder;
    private final AccountUpdateEventPublisher accountUpdateEventPublisher;

    @Transactional
    public void chargeInterestForOnePosition(String username, String stockCode, Long positionId,
                                             long interestAmount, LocalDate chargedThrough) {

        LeveragePositionEntity position = leveragePositionRepository.findByIdForUpdate(positionId)
                .orElseThrow(() -> new IllegalStateException("Leverage position not found. id=" + positionId));

        UserAccountEntity account = userAccountRepository.findByUsernameForUpdate(username)
                .orElseThrow(() -> new IllegalStateException("Account not found. username=" + username));

        // 원장: 이자(−)
        cashLedgerRecorder.entries(username, account.getBalance(), "interest:" + positionId + ":" + chargedThrough)
                .add(LedgerRefType.INTEREST, -interestAmount)
                .save();

        account.setBalance(account.getBalance() - interestAmount);

        boolean wasNormal = account.getAccountStatus() == AccountStatus.NORMAL;
        if (account.getBalance() < 0 && wasNormal) {
            account.changeAccountStatus(AccountStatus.NEGATIVE, LocalDate.now());
            userAccountRedisRepository.saveAccountStatus(username, AccountStatus.NEGATIVE.name());
            log.warn("[LeverageInterest] Account converted to NEGATIVE by interest charge. username={}, balance={}",
                    username, account.getBalance());
        }

        userAccountRepository.save(account);

        // 같은 포지션·같은 청구 기준일 이자는 Redis 에 한 번만 차감 (DB 커밋 실패 후 재시도 대비)
        boolean debited = accountBalanceCommand.debitAvailableCash(username, interestAmount,
                AppliedTradeKey.ofOperation("interest", positionId + ":" + chargedThrough));
        if (!debited) {
            log.error("Redis availableCash debit failed for leverage interest. username={}, stockCode={}, interest={}",
                    username, stockCode, interestAmount);
            throw new IllegalStateException(
                    "Redis leverage interest debit failed. username=%s, stockCode=%s".formatted(username, stockCode));
        }

        position.markInterestChargedThrough(chargedThrough);
        leveragePositionRepository.save(position);

        // 커밋된 뒤 바뀐 잔고를 화면에 다시 보내게 함
        AfterCommit.run("interest account update username=" + username,
                () -> accountUpdateEventPublisher.publish(username));

        log.info("[LeverageInterest] charged. username={}, stockCode={}, positionId={}, interestAmount={}, balanceAfter={}",
                username, stockCode, positionId, interestAmount, account.getBalance());
    }
}
