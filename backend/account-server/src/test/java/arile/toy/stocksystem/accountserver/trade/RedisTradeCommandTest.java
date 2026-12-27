package arile.toy.stocksystem.accountserver.trade;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

class RedisTradeCommandTest {

    private static final String USERNAME = "user1";
    private static final String STOCK_CODE = "005930";
    // 체결 1건당 '반영 완료' 키를 함께 넘김 (같은 체결 재전달 시 Lua 가 2 반환 → 다시 반영하지 않음)
    private static final String APPLIED_KEY = "account:applied:trade:" + STOCK_CODE + ":101";
    private static final List<String> KEYS = List.of("account:" + USERNAME, APPLIED_KEY);
    private static final String TTL = String.valueOf(AppliedTradeKey.TTL_SECONDS);

    private StringRedisTemplate redisTemplate;
    private DefaultRedisScript<Long> buyTradeScript;
    private DefaultRedisScript<Long> sellTradeScript;

    private RedisTradeCommand command;

    @BeforeEach
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        buyTradeScript = new DefaultRedisScript<>("return 'buy'", Long.class);
        sellTradeScript = new DefaultRedisScript<>("return 'sell'", Long.class);
        command = new RedisTradeCommand(redisTemplate, buyTradeScript, sellTradeScript);
    }

    // 2 = 이미 반영된 체결 → 성공으로 취급
    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "2, true", "0, false", ", false"})
    @DisplayName("applyBuyTrade: ARGV 순서(수량, 총액, 원가, 종목, 체결수량, 예약감소, 가용증가, TTL)대로 buyTradeScript를 실행한다")
    void applyBuyTrade(Long result, boolean expected) {
        given(redisTemplate.execute(
                eq(buyTradeScript), eq(KEYS),
                eq("10"), eq("700000"), eq("705000"), eq(STOCK_CODE),
                eq("10"), eq("700100"), eq("100"), eq(TTL)
        )).willReturn(result);

        boolean actual = command.applyBuyTrade(
                USERNAME, STOCK_CODE, 10, 700000L, 705000L,
                10, 700100L, 100L, APPLIED_KEY);

        assertThat(actual).isEqualTo(expected);
    }

    // 매도는 '순입금액(체결금액 - 수수료 - 세금)'을 한 번에 더함 (입금과 비용 차감을 나누지 않음)
    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "2, true", "0, false", ", false"})
    @DisplayName("applySellTrade: ARGV 순서(남은수량, 남은총액, 남은원가, 종목, 순입금액, TTL)대로 sellTradeScript를 실행한다")
    void applySellTrade(Long result, boolean expected) {
        given(redisTemplate.execute(
                eq(sellTradeScript), eq(KEYS),
                eq("3"), eq("210000"), eq("211000"), eq(STOCK_CODE), eq("279000"), eq(TTL)
        )).willReturn(result);

        boolean actual = command.applySellTrade(
                USERNAME, STOCK_CODE, 3, 210000L, 211000L, 279000L, APPLIED_KEY);

        assertThat(actual).isEqualTo(expected);
    }
}
