package arile.toy.stocksystem.accountserver.useraccount.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

class RedisAccountBalanceCommandTest {

    private static final String USERNAME = "user1";
    private static final List<String> KEYS = List.of("account:" + USERNAME);

    private StringRedisTemplate redisTemplate;
    private DefaultRedisScript<Long> reserveCashScript;
    private DefaultRedisScript<Long> refundCashScript;
    private DefaultRedisScript<Long> reserveStockScript;
    private DefaultRedisScript<Long> refundStockScript;
    private DefaultRedisScript<Long> settleLeverageBuyScript;
    private DefaultRedisScript<Long> creditAvailableCashScript;
    private DefaultRedisScript<Long> debitAvailableCashScript;
    private DefaultRedisScript<Long> voidCashReservationScript;
    private DefaultRedisScript<Long> voidStockReservationScript;

    private RedisAccountBalanceCommand command;

    private static DefaultRedisScript<Long> script(String name) {
        return new DefaultRedisScript<>("return '" + name + "'", Long.class);
    }

    @BeforeEach
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        reserveCashScript = script("reserveCash");
        refundCashScript = script("refundCash");
        reserveStockScript = script("reserveStock");
        refundStockScript = script("refundStock");
        settleLeverageBuyScript = script("settleLeverageBuy");
        creditAvailableCashScript = script("creditAvailableCash");
        debitAvailableCashScript = script("debitAvailableCash");
        voidCashReservationScript = script("voidCash");
        voidStockReservationScript = script("voidStock");

        command = new RedisAccountBalanceCommand(
                redisTemplate,
                reserveCashScript,
                refundCashScript,
                reserveStockScript,
                refundStockScript,
                settleLeverageBuyScript,
                creditAvailableCashScript,
                debitAvailableCashScript,
                voidCashReservationScript,
                voidStockReservationScript
        );
    }

    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "0, false", ", false"})
    @DisplayName("reserveCash: 금액을 인자로 reserveCashScript를 실행한다")
    void reserveCash(Long result, boolean expected) {
        given(redisTemplate.execute(eq(reserveCashScript), eq(KEYS), eq("1000")))
                .willReturn(result);

        assertThat(command.reserveCash(USERNAME, 1000L)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "0, false", ", false"})
    @DisplayName("refundReservedCash: 금액을 인자로 refundCashScript를 실행한다")
    void refundReservedCash(Long result, boolean expected) {
        given(redisTemplate.execute(eq(refundCashScript), eq(KEYS), eq("500")))
                .willReturn(result);

        assertThat(command.refundReservedCash(USERNAME, 500L)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "0, false", ", false"})
    @DisplayName("reserveStock: 수량, 종목코드를 인자로 reserveStockScript를 실행한다")
    void reserveStock(Long result, boolean expected) {
        given(redisTemplate.execute(eq(reserveStockScript), eq(KEYS), eq("10"), eq("005930")))
                .willReturn(result);

        assertThat(command.reserveStock(USERNAME, "005930", 10)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "0, false", ", false"})
    @DisplayName("refundReservedStock: 수량, 종목코드를 인자로 refundStockScript를 실행한다")
    void refundReservedStock(Long result, boolean expected) {
        given(redisTemplate.execute(eq(refundStockScript), eq(KEYS), eq("5"), eq("005930")))
                .willReturn(result);

        assertThat(command.refundReservedStock(USERNAME, "005930", 5)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "0, false", ", false"})
    @DisplayName("settleLeverageBuy: 예약 차감액, 가용 증가액을 인자로 실행한다")
    void settleLeverageBuy(Long result, boolean expected) {
        given(redisTemplate.execute(eq(settleLeverageBuyScript), eq(KEYS), eq("3000"), eq("1000")))
                .willReturn(result);

        assertThat(command.settleLeverageBuy(USERNAME, 3000L, 1000L)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "0, false", ", false"})
    @DisplayName("creditAvailableCash: 금액을 인자로 creditAvailableCashScript를 실행한다")
    void creditAvailableCash(Long result, boolean expected) {
        given(redisTemplate.execute(eq(creditAvailableCashScript), eq(KEYS), eq("700")))
                .willReturn(result);

        assertThat(command.creditAvailableCash(USERNAME, 700L)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "0, false", ", false"})
    @DisplayName("debitAvailableCash: 금액을 인자로 debitAvailableCashScript를 실행한다")
    void debitAvailableCash(Long result, boolean expected) {
        given(redisTemplate.execute(eq(debitAvailableCashScript), eq(KEYS), eq("200")))
                .willReturn(result);

        assertThat(command.debitAvailableCash(USERNAME, 200L)).isEqualTo(expected);
    }

    // ===================== 반영 완료 키 버전 =====================

    private static final String APPLIED_KEY = "account:applied:liquidation:7";
    private static final String TTL = String.valueOf(arile.toy.stocksystem.accountserver.trade.AppliedTradeKey.TTL_SECONDS);
    private static final List<String> APPLIED_KEYS = List.of("account:" + USERNAME, APPLIED_KEY);

    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "2, true", "0, false", ", false"})
    @DisplayName("settleLeverageBuy(반영 키): KEYS 에 반영 키를 넣고 TTL 을 마지막 인자로 넘긴다. 2(이미 반영)도 성공")
    void settleLeverageBuyWithAppliedKey(Long result, boolean expected) {
        given(redisTemplate.execute(eq(settleLeverageBuyScript), eq(APPLIED_KEYS), eq("3000"), eq("1000"), eq(TTL)))
                .willReturn(result);

        assertThat(command.settleLeverageBuy(USERNAME, 3000L, 1000L, APPLIED_KEY)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "2, true", "0, false", ", false"})
    @DisplayName("creditAvailableCash(반영 키): 재시도로 같은 키가 다시 오면 2 → 성공으로 보고 다시 더하지 않는다")
    void creditAvailableCashWithAppliedKey(Long result, boolean expected) {
        given(redisTemplate.execute(eq(creditAvailableCashScript), eq(APPLIED_KEYS), eq("700"), eq(TTL)))
                .willReturn(result);

        assertThat(command.creditAvailableCash(USERNAME, 700L, APPLIED_KEY)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "2, true", "0, false", ", false"})
    @DisplayName("debitAvailableCash(반영 키): 반영 키와 TTL 을 함께 넘긴다")
    void debitAvailableCashWithAppliedKey(Long result, boolean expected) {
        given(redisTemplate.execute(eq(debitAvailableCashScript), eq(APPLIED_KEYS), eq("200"), eq(TTL)))
                .willReturn(result);

        assertThat(command.debitAvailableCash(USERNAME, 200L, APPLIED_KEY)).isEqualTo(expected);
    }

    // ===================== 요청 ID 멱등 버전 =====================

    private static final String REQUEST_ID = "order-reserve:user1:c-1";
    private static final List<String> REQUEST_KEYS = List.of("account:" + USERNAME, "account:req:" + REQUEST_ID);
    private static final String REQUEST_TTL = String.valueOf(AccountRequestKey.TTL_SECONDS);

    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "0, false", ", false"})
    @DisplayName("reserveCash(요청 ID): 요청 결과 키를 KEYS[2] 로 넘겨 같은 요청은 처음 결과를 그대로 돌려받는다")
    void reserveCashWithRequestId(Long result, boolean expected) {
        given(redisTemplate.execute(eq(reserveCashScript), eq(REQUEST_KEYS), eq("1000"), eq(REQUEST_TTL)))
                .willReturn(result);

        assertThat(command.reserveCash(USERNAME, 1000L, REQUEST_ID)).isEqualTo(expected);
    }

    @Test
    @DisplayName("reserveCash(요청 ID 없음): 계좌 키만으로 실행한다")
    void reserveCashWithoutRequestId() {
        given(redisTemplate.execute(eq(reserveCashScript), eq(KEYS), eq("1000"))).willReturn(1L);

        assertThat(command.reserveCash(USERNAME, 1000L, null)).isTrue();
    }

    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "0, false", ", false"})
    @DisplayName("reserveStock(요청 ID): 수량, 종목코드, TTL 순서로 넘긴다")
    void reserveStockWithRequestId(Long result, boolean expected) {
        given(redisTemplate.execute(eq(reserveStockScript), eq(REQUEST_KEYS), eq("10"), eq("005930"), eq(REQUEST_TTL)))
                .willReturn(result);

        assertThat(command.reserveStock(USERNAME, "005930", 10, REQUEST_ID)).isEqualTo(expected);
    }

    @Test
    @DisplayName("refundReservedCash·refundReservedStock(요청 ID): 같은 요청 결과 키 방식으로 한 번만 환불한다")
    void refundWithRequestId() {
        given(redisTemplate.execute(eq(refundCashScript), eq(REQUEST_KEYS), eq("500"), eq(REQUEST_TTL))).willReturn(1L);
        given(redisTemplate.execute(eq(refundStockScript), eq(REQUEST_KEYS), eq("5"), eq("005930"), eq(REQUEST_TTL))).willReturn(1L);

        assertThat(command.refundReservedCash(USERNAME, 500L, REQUEST_ID)).isTrue();
        assertThat(command.refundReservedStock(USERNAME, "005930", 5, REQUEST_ID)).isTrue();
    }

    @ParameterizedTest(name = "저장 값={0} → {1}")
    @CsvSource(value = {"1, true", "0, false", "NULL, NULL"}, nullValues = "NULL")
    @DisplayName("findRequestResult: 요청 결과 키 값이 1이면 true, 0이면 false, 없으면 null")
    @SuppressWarnings("unchecked")
    void findRequestResult(String stored, Boolean expected) {
        org.springframework.data.redis.core.ValueOperations<String, String> valueOps =
                org.mockito.Mockito.mock(org.springframework.data.redis.core.ValueOperations.class);
        given(redisTemplate.opsForValue()).willReturn(valueOps);
        given(valueOps.get("account:req:" + REQUEST_ID)).willReturn(stored);

        assertThat(command.findRequestResult(REQUEST_ID)).isEqualTo(expected);
    }

    @Test
    @DisplayName("findRequestResult: 요청 ID 가 null 이면 Redis 를 조회하지 않고 null")
    void findRequestResultWithoutId() {
        assertThat(command.findRequestResult(null)).isNull();
        org.mockito.Mockito.verifyNoInteractions(redisTemplate);
    }

    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "3, true", "0, false", ", false"})
    @DisplayName("refundReservedCash(예약 시각): TTL 뒤에 예약 시각을 넘기고, 3(정산 이전 예약 → 할 일 없음)도 처리 완료")
    void refundCashWithReservedAt(Long result, boolean expected) {
        given(redisTemplate.execute(eq(refundCashScript), eq(REQUEST_KEYS), eq("500"), eq(REQUEST_TTL), eq("1766000000000")))
                .willReturn(result);

        assertThat(command.refundReservedCash(USERNAME, 500L, REQUEST_ID, 1_766_000_000_000L)).isEqualTo(expected);
    }

    @Test
    @DisplayName("refundReservedStock(예약 시각): 수량, 종목코드, TTL, 예약 시각 순서")
    void refundStockWithReservedAt() {
        given(redisTemplate.execute(eq(refundStockScript), eq(REQUEST_KEYS), eq("5"), eq("005930"), eq(REQUEST_TTL), eq("42")))
                .willReturn(3L);

        assertThat(command.refundReservedStock(USERNAME, "005930", 5, REQUEST_ID, 42L)).isTrue();
    }

    // ===================== 결과를 모르는 예약 무효화(void) =====================

    private static final List<String> VOID_KEYS = List.of(
            "account:" + USERNAME, "account:req:" + REQUEST_ID, "account:req:" + REQUEST_ID + ":void");

    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "2, true", "3, true", "4, true", "0, false", ", false"})
    @DisplayName("voidCashReservation: 1(환불)·2(이미 무효)·3(예약된 적 없음)·4(정산 이전 예약) 모두 처리 완료")
    void voidCashReservation(Long result, boolean expected) {
        given(redisTemplate.execute(eq(voidCashReservationScript), eq(VOID_KEYS), eq("1000"), eq(REQUEST_TTL)))
                .willReturn(result);

        assertThat(command.voidCashReservation(USERNAME, 1000L, REQUEST_ID)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "스크립트 결과={0} → {1}")
    @CsvSource({"1, true", "2, true", "3, true", "0, false", ", false"})
    @DisplayName("voidStockReservation: 수량, 종목코드, TTL 순서로 넘긴다")
    void voidStockReservation(Long result, boolean expected) {
        given(redisTemplate.execute(eq(voidStockReservationScript), eq(VOID_KEYS), eq("10"), eq("005930"), eq(REQUEST_TTL)))
                .willReturn(result);

        assertThat(command.voidStockReservation(USERNAME, "005930", 10, REQUEST_ID)).isEqualTo(expected);
    }

    @Test
    @DisplayName("voidCashReservation(예약 시각): TTL 뒤에 예약 시각을 붙인다")
    void voidCashWithReservedAt() {
        given(redisTemplate.execute(eq(voidCashReservationScript), eq(VOID_KEYS), eq("1000"), eq(REQUEST_TTL), eq("7")))
                .willReturn(4L);

        assertThat(command.voidCashReservation(USERNAME, 1000L, REQUEST_ID, 7L)).isTrue();
    }
}
