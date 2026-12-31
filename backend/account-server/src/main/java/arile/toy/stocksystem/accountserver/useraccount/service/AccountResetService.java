package arile.toy.stocksystem.accountserver.useraccount.service;

import arile.toy.stocksystem.accountserver.leverage.repository.LeveragePositionRepository;
import arile.toy.stocksystem.accountserver.leverage.service.LeveragePositionSettleService;
import arile.toy.stocksystem.accountserver.ledger.entity.LedgerRefType;
import arile.toy.stocksystem.accountserver.ledger.service.CashLedgerRecorder;
import arile.toy.stocksystem.accountserver.rank.dto.RankLevel;
import arile.toy.stocksystem.accountserver.rank.repository.UserRankRepository;
import arile.toy.stocksystem.accountserver.useraccount.dto.AccountStatus;
import arile.toy.stocksystem.accountserver.useraccount.entity.UserAccountEntity;
import arile.toy.stocksystem.accountserver.useraccount.repository.UserAccountRepository;
import arile.toy.stocksystem.accountserver.userstock.repository.UserStockRepository;
import arile.toy.stocksystem.accountserver.userstock.service.UserStockService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Optional;
import java.util.Set;

/**
 * 계좌 초기화 — 정지(SUSPENDED)된 계좌를 되살리는 유일한 방법
 * 한 트랜잭션에서
 *  - 현물 보유·레버리지 포지션(대출 포함) 삭제
 *  - 현금 = 초기 자금, 상태 = NORMAL
 *  - 원장 RESET 한 줄 (초기 자금 − 직전 잔고) → 원장 합계 == 잔고 유지
 *  - 등급: RP·등급·배치 참여 여부를 개설 때 상태로, 전일 자산 = 초기 자금 (등급 이력 rank_history 는 남김)
 * 커밋 뒤 Redis(현금·보유·레버리지)를 DB 기준으로 다시 씀 (장 마감 정산과 같은 경로)
 * 미체결 주문이 없을 때(장 마감 뒤)만 호출해야 함 → bff 가 장 상태·미체결 여부를 먼저 확인
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountResetService {

    private final UserAccountRepository userAccountRepository;
    private final UserStockRepository userStockRepository;
    private final LeveragePositionRepository leveragePositionRepository;
    private final UserRankRepository userRankRepository;
    private final CashLedgerRecorder cashLedgerRecorder;
    private final UserAccountService userAccountService;
    private final UserStockService userStockService;
    private final LeveragePositionSettleService leveragePositionSettleService;

    @Value("${account.initial-balance}")
    private long initialBalance;

    /** @return 계좌가 없으면 false */
    @Transactional
    public boolean reset(String username) {
        Optional<UserAccountEntity> found = userAccountRepository.findByUsernameForUpdate(username);
        if (found.isEmpty()) {
            return false;
        }
        UserAccountEntity account = found.get();
        long before = account.getBalance();

        userStockRepository.deleteByUsername(username);
        leveragePositionRepository.deleteByUsername(username);

        cashLedgerRecorder.entries(username, before, "reset:" + System.currentTimeMillis())
                .add(LedgerRefType.RESET, initialBalance - before)
                .save();
        account.setBalance(initialBalance);
        account.changeAccountStatus(AccountStatus.NORMAL, null);
        userAccountRepository.save(account);

        userRankRepository.findByUsername(username).ifPresent(rank -> {
            rank.setRp(RankLevel.BRONZE_5.getRpLower());
            rank.setEntered(false);
            rank.setCurrentLevel(RankLevel.UNRANKED);
            rank.setPreviousDayTotalAsset(initialBalance);
            rank.setDailyTradeAmount(0L);
            userRankRepository.save(rank);
        });

        log.info("Account reset. username={}, balanceBefore={}, balanceAfter={}", username, before, initialBalance);

        // Redis 는 DB 커밋 뒤에 DB 기준으로 다시 씀 (롤백되면 건드리지 않음)
        Set<String> target = Set.of(username);
        Runnable rebuild = () -> {
            userAccountService.rebuildAccounts(target);
            userStockService.settleStocks(target);
            leveragePositionSettleService.settleLeveragePositions(target);
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    rebuild.run();
                }
            });
        } else {
            rebuild.run();
        }
        return true;
    }
}
