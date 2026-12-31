package arile.toy.stocksystem.accountserver.useraccount.service;

import arile.toy.stocksystem.accountserver.rank.entity.UserRankEntity;
import arile.toy.stocksystem.accountserver.rank.repository.UserRankRepository;
import arile.toy.stocksystem.accountserver.useraccount.dto.UserAccountMessage;
import arile.toy.stocksystem.accountserver.useraccount.entity.UserAccountEntity;
import arile.toy.stocksystem.accountserver.useraccount.event.publisher.AccountUpdateEventPublisher;
import arile.toy.stocksystem.accountserver.useraccount.repository.UserAccountRedisRepository;
import arile.toy.stocksystem.accountserver.useraccount.repository.UserAccountRepository;
import arile.toy.stocksystem.accountserver.ledger.entity.LedgerRefType;
import arile.toy.stocksystem.accountserver.ledger.service.CashLedgerRecorder;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

@Service
@RequiredArgsConstructor
@Slf4j
public class UserAccountService {

    private final UserAccountRepository userAccountRepository;
    private final UserAccountRedisRepository userAccountRedisRepository;
    private final UserRankRepository userRankRepository;
    private final AccountUpdateEventPublisher accountUpdateEventPublisher;
    private final CashLedgerRecorder cashLedgerRecorder;

    @Value("${account.initial-balance}")
    private long initialBalance;

    // 정산 불일치 메트릭 (다른 컴포넌트와 같은 방식: 기본은 전역 레지스트리, 스프링이 주입)
    private MeterRegistry meterRegistry = Metrics.globalRegistry;

    @Autowired
    public void setMeterRegistry(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Transactional
    public void createAccountIfAbsent(String username) {

        if (userAccountRepository.existsByUsername(username)) {
            log.warn("UserAccount already exists. userId={}", username);
            return;
        }

        var userAccountEntity =
                UserAccountEntity.of(username, initialBalance);

        userAccountRepository.save(userAccountEntity);
        userRankRepository.save(UserRankEntity.of(username, initialBalance));
        // 원장: 초기 자금(+) → 원장 합계 == 잔고 대사의 시작점
        cashLedgerRecorder.entries(username, 0L, "initial")
                .add(LedgerRefType.INITIAL, initialBalance)
                .save();

        log.info("UserAccount created. username={}, cash={}", username, initialBalance);

        userAccountRedisRepository.save(userAccountEntity.getUsername(),
                UserAccountMessage.of(userAccountEntity.getUsername(), initialBalance, 0L,
                        new HashMap<>()));
    }

    /**
     * 장 마감 정산: Redis 현금 상태를 DB 잔고에 맞춘다.
     *
     * DB 잔고를 정답으로 사용
     * - Redis(가용 + 예약)를 정답으로 쓰면 그 값을 다시 Redis 에 쓰게 되어, 한 번 어긋나면 계속 어긋난 채로 남고
     *   Redis 키가 사라지면(0 으로 간주) 잔고가 0 으로 보인다
     * - DB balance 는 체결·이자·청산 반영 때마다 트랜잭션으로 갱신되는 원장 값이고, 장 마감 뒤에는 미체결 주문이 모두
     *   취소되어 예약금이 0 이어야 하므로 → available = DB balance, reserved = 0, 계좌 상태도 DB 값으로 맞춤
     * - 보유 종목(stocks)은 같은 정산 흐름의 UserStockService.settleStocks 가 DB 기준으로 다시 씀
     * - 장중에는 호출하면 안 됨 (미체결 주문의 예약금까지 풀림). 관리자 재구축도 장 마감 뒤에만 /internal/accounts/settle-all
     */
    @Transactional
    public void settleAccounts(Set<String> usernames) {
        syncFromDb(usernames, true);
    }

    /**
     * 관리 작업(계좌 초기화·기업 행위)으로 DB 잔고·상태를 바꾼 뒤 Redis 를 DB 기준으로 다시 씀
     * 정산과 같은 처리지만 일부러 바꾼 값이라 불일치(account.settlement.mismatch)로 세지 않음
     */
    @Transactional
    public void rebuildAccounts(Set<String> usernames) {
        syncFromDb(usernames, false);
    }

    private void syncFromDb(Set<String> usernames, boolean settlement) {

        int mismatched = 0;
        // 정산 시작 시각: 이 시각 이전에 잡힌 예약은 이번 정산으로 풀리므로, 늦게 도착한 그 환불은 무시됨
        long settledAt = System.currentTimeMillis();

        for (String username : usernames) {
            Optional<UserAccountEntity> optionalAccount = userAccountRepository.findByUsername(username);

            if (optionalAccount.isEmpty()) {
                log.warn("Account not found for user {}", username);
                continue;
            }

            UserAccountEntity account = optionalAccount.get();
            long dbBalance = account.getBalance();
            String dbStatus = account.getAccountStatus().name();

            UserAccountMessage redisAccount = userAccountRedisRepository.findByUsername(username);

            if (redisAccount == null) {
                // Redis 에 계좌가 없으면(유실·재기동) 0 으로 보지 않고 DB 로 다시 적재
                log.error("Redis account missing. Rebuilding from DB. username={}, dbBalance={}", username, dbBalance);
            } else {
                long redisAvailable = redisAccount.availableCash() == null ? 0L : redisAccount.availableCash();
                long redisReserved = redisAccount.reservedCash() == null ? 0L : redisAccount.reservedCash();

                if (redisAvailable == dbBalance && redisReserved == 0 && dbStatus.equals(redisAccount.accountStatus())) {
                    log.info("Redis balance in sync for user {}", username);
                    userAccountRedisRepository.markSettled(username, settledAt);
                    continue;
                }

                if (settlement) {
                    log.warn("Redis balance out of sync for user {}. DB balance={}, status={} / Redis available={}, reserved={}, status={}",
                            username, dbBalance, dbStatus, redisAvailable, redisReserved, redisAccount.accountStatus());
                }
            }

            // available = DB balance, reserved = 0 (stocks 필드는 건드리지 않음)
            userAccountRedisRepository.updateAccountAfterClose(username, dbBalance);
            userAccountRedisRepository.saveAccountStatus(username, dbStatus);
            userAccountRedisRepository.markSettled(username, settledAt);
            accountUpdateEventPublisher.publish(username);
            mismatched++;
        }

        if (!settlement) {
            log.info("Account Redis rebuilt from DB for {} users. changed={}", usernames.size(), mismatched);
            return;
        }

        // 불일치 건수 기록 (0 이 아니면 대사 필요 → 알림 대상)
        meterRegistry.counter("account.settlement.mismatch").increment(mismatched);

        log.info("Account settlement completed for {} users. mismatched={}", usernames.size(), mismatched);
    }

    @Transactional
    public void settleAllAccounts() {
        Set<String> allUsernames = new HashSet<>(userAccountRepository.findAllUsernames());
        settleAccounts(allUsernames);
    }
}
