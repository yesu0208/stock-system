package arile.toy.stocksystem.bffserver.account.service;

import arile.toy.stocksystem.bffserver.account.dto.AccountSnapshot;
import arile.toy.stocksystem.bffserver.exception.server.RedisAccountNotFoundException;
import arile.toy.stocksystem.bffserver.portfolio.service.PortfolioCalculator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 시세가 바뀔 때의 계좌·포트폴리오 평가 푸시를 '그 종목 보유자만 + 사용자별 최대 300ms 에 한 번'으로 묶음
 *
 * 틱마다 접속자 전원을 다시 계산하면 접속자 N명 × 초당 틱 수백 건 = 초당 수만 번의 Redis 읽기·계산·STOMP 전송이 되므로
 * 다시 보낼 대상만 표시해 두고 주기적으로 한 번에 보냄
 *
 * - 틱: 그 종목을 가진 접속자만 '다시 보낼 대상'으로 표시 (보유 종목은 마지막 스냅샷에서 알아 둠, 모르면 일단 표시)
 * - 주기마다(valuation.push-interval-ms, 기본 300ms): 표시된 사용자만 계좌를 한 번 읽어 계좌·포트폴리오를 함께 계산해 보냄
 *   (사용자당 초당 최대 약 3번 → 화면은 거의 실시간, 부하는 접속자 수에 비례하는 수준으로 제한)
 * - 잔고가 바뀐 이벤트(체결·정산 등)는 기다리지 않고 바로 보냄 (pushNow)
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ValuationPushScheduler {

    private final AccountPullService accountPullService;
    private final AccountCalculator accountCalculator;
    private final PortfolioCalculator portfolioCalculator;
    private final SimpMessagingTemplate messagingTemplate;
    // 접속자 목록은 호출부(틱 리스너)가 넘겨줌: UserRedisSubscriptionRegistry 를 직접 의존하면
    // registry → 계좌 이벤트 구독자 → 이 클래스 → registry 로 순환 의존이 생겨 기동이 실패함

    /** 사용자별 보유 종목 (현물 + 레버리지). 없으면 아직 모름 → 아무 틱에나 한 번 계산해서 알아냄 */
    private final Map<String, Set<String>> heldStockCodes = new ConcurrentHashMap<>();

    /** 다음 주기에 다시 보낼 사용자 */
    private final Set<String> dirty = ConcurrentHashMap.newKeySet();

    /** 시세 틱: 그 종목 보유자(또는 아직 모르는 사용자)만 표시 */
    public void onTick(String stockCode, Set<String> connectedUsernames) {
        heldStockCodes.keySet().retainAll(connectedUsernames);   // 끊긴 사용자는 잊음
        for (String username : connectedUsernames) {
            Set<String> held = heldStockCodes.get(username);
            if (held == null || held.contains(stockCode)) {
                dirty.add(username);
            }
        }
    }

    @Scheduled(fixedDelayString = "${valuation.push-interval-ms:300}")
    public void flush() {
        Iterator<String> it = dirty.iterator();
        while (it.hasNext()) {
            String username = it.next();
            it.remove();
            pushNow(username);   // 그사이 끊겼다면 STOMP 가 보낼 세션이 없어 아무 일도 없음
        }
    }

    /** 계좌를 한 번 읽어 계좌·포트폴리오를 함께 보냄. 실패해도 예외를 던지지 않음 (다른 사용자 푸시를 막지 않게) */
    public void pushNow(String username) {
        AccountSnapshot snapshot;
        try {
            snapshot = accountPullService.getAccountMessage(username);
        } catch (RedisAccountNotFoundException e) {
            heldStockCodes.put(username, Set.of());   // 계좌가 생기면 잔고 변경 이벤트로 다시 알게 됨
            log.debug("No account data found for username={}. Skip valuation push.", username);
            return;
        } catch (Exception e) {
            log.error("Failed to read account for valuation push. username={}", username, e);
            return;
        }

        heldStockCodes.put(username, holdings(snapshot));

        try {
            messagingTemplate.convertAndSendToUser(username, "/sub/account", accountCalculator.calculate(username, snapshot));
        } catch (Exception e) {
            log.error("Failed to push account for username={}", username, e);
        }
        try {
            messagingTemplate.convertAndSendToUser(username, "/sub/portfolio", portfolioCalculator.calculate(username, snapshot));
        } catch (Exception e) {
            log.error("Failed to push portfolio for username={}", username, e);
        }
    }

    private static Set<String> holdings(AccountSnapshot snapshot) {
        Set<String> codes = new HashSet<>();
        if (snapshot.stocks() != null) {
            codes.addAll(snapshot.stocks().keySet());
        }
        if (snapshot.leveragePositions() != null) {
            // 레버리지 포지션 키는 "005930:X2"
            snapshot.leveragePositions().keySet().forEach(key -> codes.add(key.split(":", 2)[0]));
        }
        return codes;
    }

    /** 테스트용 */
    boolean isDirty(String username) {
        return dirty.contains(username);
    }
}
