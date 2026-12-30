package arile.toy.stocksystem.bffserver.market.halt;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 관리자 긴급 주문 차단 스위치 (kill switch) + 종목 거래 상태 조회
 * stock-server TradingHaltService 가 같은 키를 읽어 신규 주문을 거절함 (취소는 허용)
 *  - trading:halt:all       전체 차단
 *  - trading:halt:{종목}     종목 차단
 * 종목 상태 표시용 키(stock-server 가 씀): trading:vi:{종목}(VI 진행 중), trading:exchange-halt:{종목}(거래소 거래정지)
 */
@Service
@RequiredArgsConstructor
public class TradingHaltAdminService {

    public static final String HALT_ALL_KEY = "trading:halt:all";
    public static final String HALT_STOCK_PREFIX = "trading:halt:";
    public static final String VI_PREFIX = "trading:vi:";
    public static final String EXCHANGE_HALT_PREFIX = "trading:exchange-halt:";

    private static final Pattern STOCK_CODE = Pattern.compile("^\\d{6}$");

    private final StringRedisTemplate redisTemplate;

    /** 종목 코드 형식(6자리 숫자) 확인 → 아니면 400 */
    public static void requireStockCode(String stockCode) {
        if (stockCode == null || !STOCK_CODE.matcher(stockCode).matches()) {
            throw new ClientErrorException(HttpStatus.BAD_REQUEST, "종목 코드는 6자리 숫자여야 합니다.");
        }
    }

    /** stockCode 가 null 이면 전체 */
    public void setHalted(String stockCode, boolean halted) {
        String key = stockCode == null ? HALT_ALL_KEY : HALT_STOCK_PREFIX + stockCode;
        if (halted) {
            redisTemplate.opsForValue().set(key, "1");
        } else {
            redisTemplate.delete(key);
        }
    }

    /** 종목 거래 상태: HALTED(관리자 차단·거래소 정지) > VI > NORMAL */
    public TradingStatus status(String stockCode) {
        List<String> values = redisTemplate.opsForValue().multiGet(Arrays.asList(
                HALT_ALL_KEY, HALT_STOCK_PREFIX + stockCode, EXCHANGE_HALT_PREFIX + stockCode, VI_PREFIX + stockCode));
        if (values == null) {
            return TradingStatus.NORMAL;
        }
        if (present(values, 0) || present(values, 1) || present(values, 2)) {
            return TradingStatus.HALTED;
        }
        return present(values, 3) ? TradingStatus.VI : TradingStatus.NORMAL;
    }

    public boolean isAllHalted() {
        return present(Arrays.asList(redisTemplate.opsForValue().get(HALT_ALL_KEY)), 0);
    }

    private static boolean present(List<String> values, int index) {
        if (index >= values.size()) {
            return false;
        }
        String value = values.get(index);
        return value != null && !value.isBlank() && !"0".equals(value) && !"false".equalsIgnoreCase(value);
    }

    public enum TradingStatus {
        NORMAL, VI, HALTED
    }
}
