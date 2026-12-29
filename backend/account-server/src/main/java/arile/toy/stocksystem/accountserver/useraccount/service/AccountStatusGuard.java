package arile.toy.stocksystem.accountserver.useraccount.service;

import arile.toy.stocksystem.accountserver.useraccount.dto.AccountStatus;
import arile.toy.stocksystem.accountserver.useraccount.repository.UserAccountRedisRepository;
import arile.toy.stocksystem.accountserver.useraccount.repository.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class AccountStatusGuard {

    private final UserAccountRepository userAccountRepository;
    private final UserAccountRedisRepository userAccountRedisRepository;

    /** 매수(현금 예약) 허용 여부. NEGATIVE/SUSPENDED 모두 매수 금지. */
    public boolean allowBuy(String username) {
        AccountStatus status = resolveStatus(username);
        return status == AccountStatus.NORMAL;
    }

    /** 매도(재고 예약) 허용 여부. NEGATIVE는 매도 허용(부족분 해소 유도), SUSPENDED만 금지. */
    public boolean allowSell(String username) {
        AccountStatus status = resolveStatus(username);
        return status != AccountStatus.SUSPENDED;
    }

    /**
     * Redis 계좌 해시의 accountStatus 를 먼저 읽고, 없을 때만 DB 조회.
     * 예약 요청마다 DB 를 조회하면 주문 1건당 DB 왕복이 1번 늘어난다.
     * Redis 상태는 상태를 바꾸는 모든 곳(이자·청산·레버리지 매도·음수 정리·정산)에서 함께 갱신된다.
     */
    private AccountStatus resolveStatus(String username) {
        try {
            String cached = userAccountRedisRepository.findAccountStatus(username);
            if (cached != null) {
                return AccountStatus.valueOf(cached);
            }
        } catch (IllegalArgumentException e) {
            log.warn("Unknown account status in Redis. Falling back to DB. username={}", username);
        }
        return userAccountRepository.findByUsername(username)
                .map(account -> account.getAccountStatus())
                .orElse(AccountStatus.NORMAL); // 계좌가 없으면(신규 유저 등) 기본 정상 취급 — 다른 검증 단계에서 걸러짐
    }
}
