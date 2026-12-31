package arile.toy.stocksystem.accountserver.corporate.service;

import arile.toy.stocksystem.accountserver.corporate.dto.CorporateActionResult;
import arile.toy.stocksystem.accountserver.corporate.dto.DividendRequest;
import arile.toy.stocksystem.accountserver.corporate.dto.SplitRequest;
import arile.toy.stocksystem.accountserver.ledger.entity.CashLedgerEntity;
import arile.toy.stocksystem.accountserver.ledger.entity.LedgerRefType;
import arile.toy.stocksystem.accountserver.ledger.repository.CashLedgerRepository;
import arile.toy.stocksystem.accountserver.ledger.service.CashLedgerRecorder;
import arile.toy.stocksystem.accountserver.leverage.dto.LeverageRatio;
import arile.toy.stocksystem.accountserver.leverage.entity.LeveragePositionEntity;
import arile.toy.stocksystem.accountserver.leverage.repository.LeveragePositionRepository;
import arile.toy.stocksystem.accountserver.leverage.service.LeveragePositionSettleService;
import arile.toy.stocksystem.accountserver.useraccount.entity.UserAccountEntity;
import arile.toy.stocksystem.accountserver.useraccount.repository.ProcessedRequestRepository;
import arile.toy.stocksystem.accountserver.useraccount.repository.UserAccountRepository;
import arile.toy.stocksystem.accountserver.useraccount.service.UserAccountService;
import arile.toy.stocksystem.accountserver.userstock.entity.UserStockEntity;
import arile.toy.stocksystem.accountserver.userstock.repository.UserStockRepository;
import arile.toy.stocksystem.accountserver.userstock.service.UserStockService;
import org.assertj.core.groups.Tuple;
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

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;

@DataJpaTest
@ActiveProfiles("test")
@Import({CorporateActionService.class, CashLedgerRecorder.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("[Service] 기업 행위(분할·병합·배당) 반영 테스트")
class CorporateActionServiceTest {

    @Autowired private CorporateActionService sut;
    @Autowired private UserAccountRepository userAccountRepository;
    @Autowired private UserStockRepository userStockRepository;
    @Autowired private LeveragePositionRepository leveragePositionRepository;
    @Autowired private CashLedgerRepository cashLedgerRepository;
    @Autowired private ProcessedRequestRepository processedRequestRepository;

    @MockitoBean private UserAccountService userAccountService;
    @MockitoBean private UserStockService userStockService;
    @MockitoBean private LeveragePositionSettleService leveragePositionSettleService;

    @BeforeEach
    void setUp() {
        cashLedgerRepository.deleteAll();
        processedRequestRepository.deleteAll();
        userStockRepository.deleteAll();
        leveragePositionRepository.deleteAll();
        userAccountRepository.deleteAll();
        userAccountRepository.save(UserAccountEntity.of("u1", 1_000_000L));
        userAccountRepository.save(UserAccountEntity.of("u2", 1_000_000L));
    }

    private long balance(String username) {
        return userAccountRepository.findByUsername(username).orElseThrow().getBalance();
    }

    @Test
    @DisplayName("1→5 분할: 수량 ×5, 매입금액·원가는 그대로 (평단 ÷5), 단주 없음")
    void split() {
        userStockRepository.save(UserStockEntity.of("u1", "005930", 700_000L, 700_105L, 10));
        leveragePositionRepository.save(LeveragePositionEntity.of("u2", "005930", LeverageRatio.X2, 4, 280_000L, 280_042L));

        CorporateActionResult result = sut.applySplit(new SplitRequest("a1", "005930", 1, 5, 14_000));

        UserStockEntity stock = userStockRepository.findByUsername("u1").get(0);
        assertThat(stock.getQuantity()).isEqualTo(50);
        assertThat(stock.getAmount()).isEqualTo(700_000L);
        assertThat(stock.getCostAmount()).isEqualTo(700_105L);
        LeveragePositionEntity position = leveragePositionRepository.findByUsername("u2").get(0);
        assertThat(position.getQuantity()).isEqualTo(20);
        assertThat(position.getAvailableQuantity()).isEqualTo(20);
        assertThat(result.affectedUsers()).isEqualTo(2);
        assertThat(result.cashPaid()).isZero();
        assertThat(balance("u1")).isEqualTo(1_000_000L);
        verify(userStockService).settleStocks(Set.of("u1", "u2"));
    }

    @Test
    @DisplayName("10→1 병합: 수량 ÷10 내림, 단주는 새 주식 1주 값으로 현금 지급(원장 CORPORATE_ACTION), 0주가 되면 보유 삭제")
    void merge() {
        userStockRepository.save(UserStockEntity.of("u1", "005930", 1_750_000L, 1_750_262L, 25));   // → 2주 + 0.5주
        userStockRepository.save(UserStockEntity.of("u2", "005930", 490_000L, 490_073L, 7));        // → 0주 + 0.7주

        CorporateActionResult result = sut.applySplit(new SplitRequest("a2", "005930", 10, 1, 700_000));

        assertThat(userStockRepository.findByUsername("u1").get(0).getQuantity()).isEqualTo(2);
        assertThat(userStockRepository.findByUsername("u2")).isEmpty();
        assertThat(balance("u1")).isEqualTo(1_000_000L + 350_000L);   // 0.5 × 70만
        assertThat(balance("u2")).isEqualTo(1_000_000L + 490_000L);   // 0.7 × 70만
        assertThat(result.cashPaid()).isEqualTo(840_000L);
        assertThat(cashLedgerRepository.findAllByUsernameOrderByLedgerIdAsc("u1"))
                .extracting(CashLedgerEntity::getRefType, CashLedgerEntity::getAmount, CashLedgerEntity::getRefId)
                .containsExactly(Tuple.tuple(LedgerRefType.CORPORATE_ACTION, 350_000L, "corporate:a2"));
    }

    @Test
    @DisplayName("병합으로 레버리지 포지션이 0주가 되면 단주 대금으로 대출을 갚고 포지션을 지운다")
    void merge_leverageToZero() {
        leveragePositionRepository.save(LeveragePositionEntity.of("u1", "005930", LeverageRatio.X2, 5, 350_000L, 350_052L));
        long loan = leveragePositionRepository.findByUsername("u1").get(0).getLoanAmount();

        sut.applySplit(new SplitRequest("a3", "005930", 10, 1, 700_000));   // 0.5주 → 35만

        assertThat(leveragePositionRepository.findByUsername("u1")).isEmpty();
        assertThat(balance("u1")).isEqualTo(1_000_000L + 350_000L - loan);
    }

    @Test
    @DisplayName("현금 배당: (현물 + 레버리지) 수량 × 1주당 배당, 원천징수 15.4% 절사 → 원장 DIVIDEND·TAX")
    void dividend() {
        userStockRepository.save(UserStockEntity.of("u1", "005930", 700_000L, 700_105L, 10));
        leveragePositionRepository.save(LeveragePositionEntity.of("u1", "005930", LeverageRatio.X2, 3, 210_000L, 210_031L));

        CorporateActionResult result = sut.applyDividend(new DividendRequest("d1", "005930", 361));

        long gross = 13 * 361L;                 // 4,693
        long tax = gross * 154 / 1000;          // 722.722 → 722
        assertThat(balance("u1")).isEqualTo(1_000_000L + gross - tax);
        assertThat(result.cashPaid()).isEqualTo(gross - tax);
        assertThat(cashLedgerRepository.findAllByUsernameOrderByLedgerIdAsc("u1"))
                .extracting(CashLedgerEntity::getRefType, CashLedgerEntity::getAmount)
                .containsExactly(
                        Tuple.tuple(LedgerRefType.DIVIDEND, gross),
                        Tuple.tuple(LedgerRefType.TAX, -tax));
        assertThat(balance("u2")).isEqualTo(1_000_000L);   // 미보유자는 그대로
    }

    @Test
    @DisplayName("같은 actionId 는 한 번만 반영한다")
    void idempotent() {
        userStockRepository.save(UserStockEntity.of("u1", "005930", 700_000L, 700_105L, 10));

        sut.applySplit(new SplitRequest("a4", "005930", 1, 2, 0));
        CorporateActionResult again = sut.applySplit(new SplitRequest("a4", "005930", 1, 2, 0));

        assertThat(again.alreadyApplied()).isTrue();
        assertThat(userStockRepository.findByUsername("u1").get(0).getQuantity()).isEqualTo(20);
    }

    @Test
    @DisplayName("잘못된 입력은 IllegalArgumentException (400)")
    void invalid() {
        assertThatThrownBy(() -> sut.applySplit(new SplitRequest("a5", "005930", 1, 1, 0))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> sut.applySplit(new SplitRequest("", "005930", 1, 2, 0))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> sut.applyDividend(new DividendRequest("d2", "ABC", 10))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> sut.applyDividend(new DividendRequest("d3", "005930", 0))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("변환 계산: 수량 × to / from 내림, 단주 대금 내림")
    void convert() {
        assertThat(CorporateActionService.convert(25, new SplitRequest("x", "005930", 10, 1, 700_000)))
                .isEqualTo(new CorporateActionService.Converted(2, 350_000));
        assertThat(CorporateActionService.convert(3, new SplitRequest("x", "005930", 2, 3, 1_001)))
                .isEqualTo(new CorporateActionService.Converted(4, 500));   // 4.5주 → 4주 + 0.5 × 1,001 = 500.5 → 500
        assertThat(CorporateActionService.dividendTax(1_000)).isEqualTo(154);
    }
}
