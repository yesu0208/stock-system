package arile.toy.stocksystem.accountserver.useraccount.service;

import arile.toy.stocksystem.accountserver.ledger.entity.CashLedgerEntity;
import arile.toy.stocksystem.accountserver.ledger.entity.LedgerRefType;
import arile.toy.stocksystem.accountserver.ledger.repository.CashLedgerRepository;
import arile.toy.stocksystem.accountserver.ledger.service.CashLedgerRecorder;
import arile.toy.stocksystem.accountserver.leverage.dto.LeverageRatio;
import arile.toy.stocksystem.accountserver.leverage.entity.LeveragePositionEntity;
import arile.toy.stocksystem.accountserver.leverage.repository.LeveragePositionRepository;
import arile.toy.stocksystem.accountserver.leverage.service.LeveragePositionSettleService;
import arile.toy.stocksystem.accountserver.rank.dto.RankLevel;
import arile.toy.stocksystem.accountserver.rank.entity.UserRankEntity;
import arile.toy.stocksystem.accountserver.rank.repository.UserRankRepository;
import arile.toy.stocksystem.accountserver.useraccount.dto.AccountStatus;
import arile.toy.stocksystem.accountserver.useraccount.entity.UserAccountEntity;
import arile.toy.stocksystem.accountserver.useraccount.repository.UserAccountRepository;
import arile.toy.stocksystem.accountserver.userstock.entity.UserStockEntity;
import arile.toy.stocksystem.accountserver.userstock.repository.UserStockRepository;
import arile.toy.stocksystem.accountserver.userstock.service.UserStockService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;

@DataJpaTest
@ActiveProfiles("test")
@Import({AccountResetService.class, CashLedgerRecorder.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)   // 커밋 뒤 Redis 재구축(afterCommit)까지 확인
@DisplayName("[Service] 계좌 초기화 테스트")
class AccountResetServiceTest {

    @Autowired private AccountResetService sut;
    @Autowired private UserAccountRepository userAccountRepository;
    @Autowired private UserStockRepository userStockRepository;
    @Autowired private LeveragePositionRepository leveragePositionRepository;
    @Autowired private UserRankRepository userRankRepository;
    @Autowired private CashLedgerRepository cashLedgerRepository;

    @MockitoBean private UserAccountService userAccountService;
    @MockitoBean private UserStockService userStockService;
    @MockitoBean private LeveragePositionSettleService leveragePositionSettleService;

    private static final long INITIAL = 1_000_000_000L;

    @BeforeEach
    void setUp() {
        cashLedgerRepository.deleteAll();
        userStockRepository.deleteAll();
        leveragePositionRepository.deleteAll();
        userRankRepository.deleteAll();
        userAccountRepository.deleteAll();
    }

    @Test
    @DisplayName("보유·레버리지 삭제, 현금 초기 자금·상태 NORMAL, 원장 RESET(합계 == 잔고), 등급 처음 상태, 커밋 뒤 Redis 재구축")
    void reset() {
        UserAccountEntity account = UserAccountEntity.of("u1", -5_000_000L);
        account.changeAccountStatus(AccountStatus.SUSPENDED, LocalDate.of(2026, 12, 1));
        userAccountRepository.save(account);
        userStockRepository.save(UserStockEntity.of("u1", "005930", 700_000L, 700_105L, 10));
        userStockRepository.save(UserStockEntity.of("u2", "005930", 70_000L, 70_010L, 1));   // 다른 사용자는 그대로
        leveragePositionRepository.save(LeveragePositionEntity.of("u1", "000660", LeverageRatio.X2, 5, 1_000_000L, 1_000_150L));
        UserRankEntity rank = UserRankEntity.of("u1", INITIAL);
        rank.setRp(9_999L);
        rank.setEntered(true);
        rank.setCurrentLevel(RankLevel.GOLD_1);
        rank.setHighestTierReached(RankLevel.GOLD_1);
        rank.setPreviousDayTotalAsset(1L);
        userRankRepository.save(rank);
        // 개설 때 원장(초기 자금) + 그 뒤 손실이 원장에 쌓였다고 가정: 합계 == -5,000,000
        cashLedgerRepository.save(CashLedgerEntity.of(
                "u1", LedgerRefType.INITIAL, "initial", INITIAL, INITIAL));
        cashLedgerRepository.save(CashLedgerEntity.of(
                "u1", LedgerRefType.LIQUIDATION, "liquidation:1", -INITIAL - 5_000_000L, -5_000_000L));

        assertThat(sut.reset("u1")).isTrue();

        UserAccountEntity after = userAccountRepository.findByUsername("u1").orElseThrow();
        assertThat(after.getBalance()).isEqualTo(INITIAL);
        assertThat(after.getAccountStatus()).isEqualTo(AccountStatus.NORMAL);
        assertThat(after.getNegativeBalanceStartDate()).isNull();
        assertThat(userStockRepository.findByUsername("u1")).isEmpty();
        assertThat(userStockRepository.findByUsername("u2")).hasSize(1);
        assertThat(leveragePositionRepository.findByUsername("u1")).isEmpty();
        assertThat(cashLedgerRepository.sumAmountByUsername("u1")).isEqualTo(INITIAL);
        assertThat(cashLedgerRepository.findAllByUsernameOrderByLedgerIdAsc("u1"))
                .last().satisfies(row -> {
                    assertThat(row.getRefType()).isEqualTo(LedgerRefType.RESET);
                    assertThat(row.getAmount()).isEqualTo(INITIAL + 5_000_000L);
                    assertThat(row.getBalanceAfter()).isEqualTo(INITIAL);
                });

        UserRankEntity rankAfter = userRankRepository.findByUsername("u1").orElseThrow();
        assertThat(rankAfter.getCurrentLevel()).isEqualTo(RankLevel.UNRANKED);
        assertThat(rankAfter.getEntered()).isFalse();
        assertThat(rankAfter.getRp()).isEqualTo(RankLevel.BRONZE_5.getRpLower());
        assertThat(rankAfter.getPreviousDayTotalAsset()).isEqualTo(INITIAL);
        assertThat(rankAfter.getHighestTierReached()).isEqualTo(RankLevel.GOLD_1);   // 최고 도달 기록은 남김

        var order = inOrder(userAccountService, userStockService, leveragePositionSettleService);
        order.verify(userAccountService).rebuildAccounts(Set.of("u1"));
        order.verify(userStockService).settleStocks(Set.of("u1"));
        order.verify(leveragePositionSettleService).settleLeveragePositions(Set.of("u1"));
    }

    @Test
    @DisplayName("계좌가 없으면 false, 아무것도 바꾸지 않는다")
    void notFound() {
        assertThat(sut.reset("nobody")).isFalse();
        verifyNoInteractions(userAccountService, userStockService, leveragePositionSettleService);
    }
}
