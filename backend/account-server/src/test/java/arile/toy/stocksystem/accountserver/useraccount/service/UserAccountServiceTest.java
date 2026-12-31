package arile.toy.stocksystem.accountserver.useraccount.service;

import arile.toy.stocksystem.accountserver.rank.entity.UserRankEntity;
import arile.toy.stocksystem.accountserver.rank.repository.UserRankRepository;
import arile.toy.stocksystem.accountserver.useraccount.dto.UserAccountMessage;
import arile.toy.stocksystem.accountserver.useraccount.dto.AccountStatus;
import arile.toy.stocksystem.accountserver.useraccount.entity.UserAccountEntity;
import arile.toy.stocksystem.accountserver.useraccount.event.publisher.AccountUpdateEventPublisher;
import arile.toy.stocksystem.accountserver.useraccount.repository.UserAccountRedisRepository;
import arile.toy.stocksystem.accountserver.useraccount.repository.UserAccountRepository;
import arile.toy.stocksystem.accountserver.ledger.service.CashLedgerRecorder;
import arile.toy.stocksystem.accountserver.ledger.repository.CashLedgerRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class UserAccountServiceTest {

    private static final String USERNAME = "user1";
    private static final long INITIAL_BALANCE = 1_000_000_000L;

    // 현금 원장: 실제 기록기 + 저장소 mock (저장된 줄을 확인)
    @Mock private CashLedgerRepository cashLedgerRepository;

    @Mock
    private UserAccountRepository userAccountRepository;

    @Mock
    private UserAccountRedisRepository userAccountRedisRepository;

    @Mock
    private UserRankRepository userRankRepository;

    @Mock
    private AccountUpdateEventPublisher accountUpdateEventPublisher;

    @InjectMocks
    private UserAccountService userAccountService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(userAccountService, "cashLedgerRecorder",
                new CashLedgerRecorder(cashLedgerRepository));
        ReflectionTestUtils.setField(userAccountService, "initialBalance", INITIAL_BALANCE);
    }

    @Nested
    @DisplayName("createAccountIfAbsent")
    class CreateAccountIfAbsent {

        @Test
        @DisplayName("계좌가 이미 있으면 아무것도 생성하지 않는다")
        void whenAccountExists_doesNothing() {
            given(userAccountRepository.existsByUsername(USERNAME)).willReturn(true);

            userAccountService.createAccountIfAbsent(USERNAME);

            verify(userAccountRepository, never()).save(any());
            verifyNoInteractions(userRankRepository, userAccountRedisRepository);
        }

        @Test
        @DisplayName("계좌가 없으면 초기 잔고로 계좌·랭크를 DB에 저장하고 Redis에 캐싱한다")
        void whenAccountNotExists_createsAccount() {
            given(userAccountRepository.existsByUsername(USERNAME)).willReturn(false);

            userAccountService.createAccountIfAbsent(USERNAME);

            ArgumentCaptor<UserAccountEntity> accountCaptor =
                    ArgumentCaptor.forClass(UserAccountEntity.class);
            verify(userAccountRepository).save(accountCaptor.capture());
            assertThat(accountCaptor.getValue().getUsername()).isEqualTo(USERNAME);
            assertThat(accountCaptor.getValue().getBalance()).isEqualTo(INITIAL_BALANCE);

            ArgumentCaptor<UserRankEntity> rankCaptor =
                    ArgumentCaptor.forClass(UserRankEntity.class);
            verify(userRankRepository).save(rankCaptor.capture());
            assertThat(rankCaptor.getValue().getUsername()).isEqualTo(USERNAME);
            assertThat(rankCaptor.getValue().getPreviousDayTotalAsset()).isEqualTo(INITIAL_BALANCE);

            verify(userAccountRedisRepository).save(USERNAME,
                    UserAccountMessage.of(USERNAME, INITIAL_BALANCE, 0L, Map.of()));
        }
    }

    @Nested
    @DisplayName("settleAccounts")
    class SettleAccounts {

        // 정산 기준은 DB 잔고 (Redis 가용+예약 합계를 기준으로 덮어쓰면 DB 와 어긋난 값이 굳는다)

        private void givenDbAccount(long balance, AccountStatus status) {
            UserAccountEntity account = UserAccountEntity.of(USERNAME, balance);
            if (status != AccountStatus.NORMAL) {
                account.changeAccountStatus(status, java.time.LocalDate.now());
            }
            given(userAccountRepository.findByUsername(USERNAME)).willReturn(Optional.of(account));
        }

        private void givenDbBalance(long balance) {
            givenDbAccount(balance, AccountStatus.NORMAL);
        }

        private void givenRedis(Long availableCash, Long reservedCash, String status) {
            given(userAccountRedisRepository.findByUsername(USERNAME))
                    .willReturn(new UserAccountMessage(USERNAME, availableCash, reservedCash, java.util.Map.of(), status));
        }

        private void givenRedisCash(Long availableCash, Long reservedCash) {
            givenRedis(availableCash, reservedCash, "NORMAL");
        }

        private void verifySyncedTo(long balance, String status) {
            verify(userAccountRedisRepository).updateAccountAfterClose(USERNAME, balance);
            verify(userAccountRedisRepository).saveAccountStatus(USERNAME, status);
            verify(userAccountRedisRepository).markSettled(eq(USERNAME), anyLong());
            verify(accountUpdateEventPublisher).publish(USERNAME);
        }

        private void verifyNotSynced() {
            verify(userAccountRedisRepository, never()).updateAccountAfterClose(anyString(), anyLong());
            verify(userAccountRedisRepository, never()).saveAccountStatus(anyString(), anyString());
            verify(accountUpdateEventPublisher, never()).publish(anyString());
        }

        @Test
        @DisplayName("DB에 계좌가 없으면 Redis를 조회하지 않고 건너뛴다")
        void whenAccountNotFound_skips() {
            given(userAccountRepository.findByUsername(USERNAME)).willReturn(Optional.empty());

            userAccountService.settleAccounts(Set.of(USERNAME));

            verifyNoInteractions(userAccountRedisRepository, accountUpdateEventPublisher);
        }

        @Test
        @DisplayName("Redis 가용현금이 DB 잔고와 같고 예약금이 0이며 상태도 같으면 동기화하지 않는다")
        void whenInSync_doesNothing() {
            givenDbBalance(10_000L);
            givenRedisCash(10_000L, 0L);

            userAccountService.settleAccounts(Set.of(USERNAME));

            verifyNotSynced();
            // 맞아 있어도 정산 시각은 기록 (이 시각 이전 예약의 늦은 환불을 무시하는 기준)
            verify(userAccountRedisRepository).markSettled(eq(USERNAME), anyLong());
        }

        @Test
        @DisplayName("Redis 합계가 DB 잔고와 다르면 DB 잔고로 Redis 를 맞추고 이벤트를 발행한다")
        void whenBalanceMismatch_syncsToDb() {
            givenDbBalance(10_000L);
            givenRedisCash(7_000L, 0L);

            userAccountService.settleAccounts(Set.of(USERNAME));

            verifySyncedTo(10_000L, "NORMAL");
        }

        @Test
        @DisplayName("합계가 같아도 예약금이 남아 있으면 예약금을 풀어 가용현금 = DB 잔고로 맞춘다")
        void whenReservedCashRemains_syncs() {
            givenDbBalance(10_000L);
            givenRedisCash(8_000L, 2_000L);

            userAccountService.settleAccounts(Set.of(USERNAME));

            verifySyncedTo(10_000L, "NORMAL");
        }

        @Test
        @DisplayName("Redis availableCash가 null이면 0으로 보고 DB 잔고로 다시 맞춘다")
        void whenAvailableCashNull_syncsToDb() {
            givenDbBalance(3_000L);
            givenRedisCash(null, 3_000L);

            userAccountService.settleAccounts(Set.of(USERNAME));

            verifySyncedTo(3_000L, "NORMAL");
        }

        @Test
        @DisplayName("Redis reservedCash가 null이면 0으로 간주한다")
        void whenReservedCashNull_treatsAsZero() {
            givenDbBalance(5_000L);
            givenRedisCash(5_000L, null);

            userAccountService.settleAccounts(Set.of(USERNAME));

            verifyNotSynced();
        }

        @Test
        @DisplayName("Redis 에 계좌가 아예 없으면(유실·재기동) 0 으로 덮지 않고 DB 값으로 다시 만든다")
        void whenRedisAccountMissing_rebuildsFromDb() {
            givenDbAccount(12_000L, AccountStatus.NEGATIVE);
            given(userAccountRedisRepository.findByUsername(USERNAME)).willReturn(null);

            userAccountService.settleAccounts(Set.of(USERNAME));

            verifySyncedTo(12_000L, "NEGATIVE");
        }

        @Test
        @DisplayName("잔고가 같아도 계좌 상태가 다르면 DB 상태로 맞춘다")
        void whenStatusMismatch_syncsStatus() {
            givenDbAccount(10_000L, AccountStatus.SUSPENDED);
            givenRedis(10_000L, 0L, "NORMAL");

            userAccountService.settleAccounts(Set.of(USERNAME));

            verifySyncedTo(10_000L, "SUSPENDED");
        }

        @Test
        @DisplayName("관리 작업 뒤 다시 쓰기(rebuildAccounts)는 정산처럼 DB 로 맞추지만 불일치 지표로 세지 않는다")
        void rebuild_syncsWithoutMismatchMetric() {
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            userAccountService.setMeterRegistry(registry);
            givenDbBalance(12_000L);
            givenRedisCash(10_000L, 0L);

            userAccountService.rebuildAccounts(Set.of(USERNAME));

            verifySyncedTo(12_000L, "NORMAL");
            assertThat(registry.find("account.settlement.mismatch").counter()).isNull();
        }
    }

    @Test
    @DisplayName("settleAllAccounts: 전체 username을 중복 없이 정산한다")
    void settleAllAccounts() {
        given(userAccountRepository.findAllUsernames()).willReturn(List.of(USERNAME, USERNAME));
        given(userAccountRepository.findByUsername(USERNAME)).willReturn(Optional.empty());

        userAccountService.settleAllAccounts();

        verify(userAccountRepository, times(1)).findByUsername(USERNAME);
    }
}
