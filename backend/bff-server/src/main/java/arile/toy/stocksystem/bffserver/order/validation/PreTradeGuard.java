package arile.toy.stocksystem.bffserver.order.validation;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import arile.toy.stocksystem.common.market.KrxPriceRules;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * bff 1차 주문 점검 — 바로 400 으로 알려 주기 위함 (최종 점검은 stock-server PreTradeCheckService)
 *  - 지정가 호가 단위(KRX 단일 호가단위, common KrxPriceRules — stock-server 와 같은 표)
 *  - 1회 수량·금액 상한 (착오 주문 방지)
 *  - 사용자별 미체결 주문·자동주문·트레일링·OTOCO·알림 개수 상한 (각자의 Redis 응답 캐시 크기)
 * 가격제한폭(기준가 ±30%)은 기준가를 아는 stock-server 가 검사
 * 개수 확인 중 Redis 오류면 막지 않음 (stock-server 점검·처리는 그대로 진행)
 */
@Slf4j
@Component
public class PreTradeGuard {

    public static final String ORDER_KEY_PREFIX = "user:order:";
    public static final String AUTO_ORDER_KEY_PREFIX = "user:auto:order:";
    public static final String TRAILING_STOP_KEY_PREFIX = "user:trailing:stop:";
    public static final String OTOCO_KEY_PREFIX = "user:otoco:";
    public static final String ALERT_KEY_PREFIX = "user:alert:";

    private final StringRedisTemplate redisTemplate;
    private final long maxQuantity;
    private final long maxAmount;
    private final int maxOpenItems;

    public PreTradeGuard(StringRedisTemplate redisTemplate,
                         @Value("${order-limits.max-quantity:1000000}") long maxQuantity,
                         @Value("${order-limits.max-amount:10000000000}") long maxAmount,
                         @Value("${order-limits.max-open-items:100}") int maxOpenItems) {
        this.redisTemplate = redisTemplate;
        this.maxQuantity = maxQuantity;
        this.maxAmount = maxAmount;
        this.maxOpenItems = maxOpenItems;
    }

    /** 일반 주문: 지정가면 호가 단위·금액, 시장가는 가격을 서버가 정하므로 수량만 */
    public void checkOrder(String username, Integer price, Integer quantity, boolean limit) {
        checkQuantity(quantity);
        if (limit) {
            checkTick(price);
            checkAmount(price, quantity);
        }
        checkOpenCount(username, ORDER_KEY_PREFIX, "미체결 주문");
    }

    /** 자동주문: 발동 후 주문 가격(지정가) 기준 */
    public void checkAutoOrder(String username, Integer orderPrice, Integer quantity) {
        checkQuantity(quantity);
        checkTick(orderPrice);
        checkAmount(orderPrice, quantity);
        checkOpenCount(username, AUTO_ORDER_KEY_PREFIX, "자동주문");
    }

    /**
     * OTOCO: 진입 가격(지정가) 기준, 가격으로 정한 익절·손절가는 호가 단위만
     * @param takeProfitPrice 가격으로 정한 익절가 (퍼센트면 null)
     * @param stopLossPrice   가격으로 정한 손절가 (퍼센트면 null)
     */
    public void checkOtoco(String username, Integer entryPrice, Integer quantity,
                           Integer takeProfitPrice, Integer stopLossPrice) {
        checkQuantity(quantity);
        checkTick(entryPrice);
        if (takeProfitPrice != null) {
            checkTick(takeProfitPrice);
        }
        if (stopLossPrice != null) {
            checkTick(stopLossPrice);
        }
        checkAmount(entryPrice, quantity);
        checkOpenCount(username, OTOCO_KEY_PREFIX, "OTOCO 주문");
    }

    /**
     * 트레일링 스탑: 주문 가격은 발동 때 서버가 정하므로 호가 단위는 보지 않음
     * 금액은 화면이 보낸 기준가(현재가) × 수량으로 1차 확인 (stock-server 가 서버 현재가로 다시 확인)
     */
    public void checkTrailingStop(String username, Integer basePrice, Integer quantity) {
        checkQuantity(quantity);
        checkAmount(basePrice, quantity);
        checkOpenCount(username, TRAILING_STOP_KEY_PREFIX, "트레일링 스탑");
    }

    public void checkAlert(String username) {
        checkOpenCount(username, ALERT_KEY_PREFIX, "가격 알림");
    }

    private void checkQuantity(Integer quantity) {
        if (quantity == null || quantity <= 0 || quantity > maxQuantity) {
            throw new ClientErrorException(HttpStatus.BAD_REQUEST,
                    "1회 주문 수량은 1주 이상 " + String.format("%,d", maxQuantity) + "주 이하여야 합니다.");
        }
    }

    private void checkTick(Integer price) {
        if (price == null || !KrxPriceRules.isOnTick(price)) {
            int tick = price == null || price <= 0 ? 1 : KrxPriceRules.tickSize(price);
            throw new ClientErrorException(HttpStatus.BAD_REQUEST,
                    "호가 단위에 맞지 않는 가격입니다. 이 가격대는 " + String.format("%,d", tick) + "원 단위로 주문할 수 있습니다.");
        }
    }

    private void checkAmount(Integer price, Integer quantity) {
        if ((long) price * quantity > maxAmount) {
            throw new ClientErrorException(HttpStatus.BAD_REQUEST,
                    "1회 주문 금액은 " + String.format("%,d", maxAmount) + "원 이하여야 합니다.");
        }
    }

    private void checkOpenCount(String username, String keyPrefix, String label) {
        long count;
        try {
            Long size = redisTemplate.opsForHash().size(keyPrefix + username);
            count = size == null ? 0 : size;
        } catch (DataAccessException e) {
            log.warn("Open item count check failed, allowing. key={}{}", keyPrefix, username, e);
            return;
        }
        if (count >= maxOpenItems) {
            throw new ClientErrorException(HttpStatus.BAD_REQUEST,
                    label + "은(는) 최대 " + maxOpenItems + "건까지 걸어 둘 수 있습니다. 기존 것을 취소한 뒤 다시 시도해 주세요.");
        }
    }
}
