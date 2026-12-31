package arile.toy.stocksystem.bffserver.account.reset;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import arile.toy.stocksystem.bffserver.market.phase.BffServerMarketPhase;
import arile.toy.stocksystem.bffserver.market.phase.BffServerMarketPhaseRegistry;
import arile.toy.stocksystem.bffserver.order.validation.PreTradeGuard;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.List;

/**
 * 계좌 초기화 요청 확인 후 account-server 에 전달
 *  - 장이 모두 끝났을 때(CLOSED)만: 주문·체결이 없어 초기화 중에 예약·체결이 끼어들지 않음
 *  - 미체결 주문·자동주문·트레일링·OTOCO 가 하나도 없을 때만
 *  - 정산 배치 중이면 account-server 가 409 → 잠시 후 다시
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountResetService {

    static final List<String> OPEN_ITEM_KEY_PREFIXES = List.of(
            PreTradeGuard.ORDER_KEY_PREFIX, PreTradeGuard.AUTO_ORDER_KEY_PREFIX,
            PreTradeGuard.TRAILING_STOP_KEY_PREFIX, PreTradeGuard.OTOCO_KEY_PREFIX);

    private final RestClient restClient;
    private final StringRedisTemplate redisTemplate;
    private final BffServerMarketPhaseRegistry marketPhaseRegistry;

    @Value("${account-api.base-url}")
    private String baseUrl;

    public void reset(String username) {
        if (marketPhaseRegistry.getGlobalPhase() != BffServerMarketPhase.CLOSED) {
            throw new ClientErrorException(HttpStatus.CONFLICT,
                    "계좌 초기화는 장이 모두 끝난 뒤(애프터마켓 종료 20:00 이후)부터 다음 장 시작 전까지만 할 수 있습니다.");
        }
        for (String prefix : OPEN_ITEM_KEY_PREFIXES) {
            Long size = redisTemplate.opsForHash().size(prefix + username);
            if (size != null && size > 0) {
                throw new ClientErrorException(HttpStatus.CONFLICT,
                        "미체결 주문이나 예약 주문이 남아 있어 초기화할 수 없습니다. 모두 취소한 뒤 다시 시도해 주세요.");
            }
        }
        try {
            restClient.post()
                    .uri(baseUrl + "/internal/accounts/{username}/reset", username)
                    .retrieve()
                    .toBodilessEntity();
            log.info("Account reset requested. username={}", username);
        } catch (HttpClientErrorException.NotFound e) {
            throw new ClientErrorException(HttpStatus.NOT_FOUND, "계좌를 찾을 수 없습니다.");
        } catch (HttpClientErrorException.Conflict e) {
            throw new ClientErrorException(HttpStatus.CONFLICT, "지금은 정산 작업 중입니다. 잠시 후 다시 시도해 주세요.");
        } catch (RestClientException e) {
            log.error("Account reset failed. username={}", username, e);
            throw new ClientErrorException(HttpStatus.SERVICE_UNAVAILABLE, "계좌 초기화에 실패했습니다. 잠시 후 다시 시도해 주세요.");
        }
    }
}
