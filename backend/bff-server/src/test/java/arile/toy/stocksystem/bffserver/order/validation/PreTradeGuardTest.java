package arile.toy.stocksystem.bffserver.order.validation;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.anyString;

@DisplayName("[Validation] bff 1차 주문 점검 테스트")
class PreTradeGuardTest {

    private HashOperations<String, Object, Object> hashOps;
    private PreTradeGuard sut;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        hashOps = mock(HashOperations.class);
        given(redis.<Object, Object>opsForHash()).willReturn(hashOps);
        given(hashOps.size(anyString())).willReturn(0L);
        sut = new PreTradeGuard(redis, 1_000_000, 10_000_000_000L, 100);
    }

    private static void assertBadRequest(Runnable call, String messagePart) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(ClientErrorException.class, e -> {
                    Assertions.assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    Assertions.assertThat(e.getMessage()).contains(messagePart);
                });
    }

    @Test
    @DisplayName("호가 단위에 맞는 지정가는 통과, 아니면 400 (그 가격대의 호가 단위를 알려 줌)")
    void tick() {
        assertThatNoException().isThrownBy(() -> sut.checkOrder("u", 70_100, 10, true));
        assertBadRequest(() -> sut.checkOrder("u", 70_150, 10, true), "100원 단위");
        assertBadRequest(() -> sut.checkOrder("u", 5_003, 10, true), "10원 단위");
        assertBadRequest(() -> sut.checkOrder("u", 700_500, 1, true), "1,000원 단위");
        assertThatNoException().isThrownBy(() -> sut.checkOrder("u", 1_999, 10, true));   // 2,000원 미만은 1원 단위
    }

    @Test
    @DisplayName("OTOCO 는 진입가와 가격으로 정한 익절·손절가의 호가 단위를 본다 (퍼센트 모드는 null 로 넘겨 건너뜀)")
    void otocoExitTick() {
        assertThatNoException().isThrownBy(() -> sut.checkOtoco("u", 70_000, 10, 73_500, 67_900));
        assertThatNoException().isThrownBy(() -> sut.checkOtoco("u", 70_000, 10, null, null));
        assertBadRequest(() -> sut.checkOtoco("u", 70_000, 10, 73_550, null), "호가 단위");
        assertBadRequest(() -> sut.checkOtoco("u", 70_000, 10, null, 67_950), "호가 단위");
    }

    @Test
    @DisplayName("시장가는 가격을 서버가 정하므로 호가 단위·금액을 보지 않는다")
    void market_skipsPrice() {
        assertThatNoException().isThrownBy(() -> sut.checkOrder("u", 70_150, 10, false));
    }

    @Test
    @DisplayName("수량 0·상한 초과, 금액 상한 초과는 400")
    void quantityAndAmount() {
        assertBadRequest(() -> sut.checkOrder("u", 70_000, 1_000_001, true), "수량");
        assertBadRequest(() -> sut.checkOrder("u", 70_000, 0, false), "수량");
        assertBadRequest(() -> sut.checkOrder("u", 500_000, 21_000, true), "금액");   // 105억
        assertBadRequest(() -> sut.checkAutoOrder("u", 500_000, 21_000), "금액");
        assertBadRequest(() -> sut.checkOtoco("u", 500_000, 21_000, null, null), "금액");
        assertBadRequest(() -> sut.checkTrailingStop("u", 70_000, 1_000_001), "수량");
        assertBadRequest(() -> sut.checkTrailingStop("u", 500_000, 21_000), "금액");   // 기준가(현재가) × 수량
    }

    @Test
    @DisplayName("사용자별 미체결·조건부 개수가 상한(100)에 닿으면 400, 각자의 캐시 키로 센다")
    void openCount() {
        given(hashOps.size("user:order:u")).willReturn(100L);
        given(hashOps.size("user:alert:u")).willReturn(99L);

        assertBadRequest(() -> sut.checkOrder("u", 70_000, 1, true), "최대 100건");
        assertThatNoException().isThrownBy(() -> sut.checkAlert("u"));

        given(hashOps.size("user:auto:order:u")).willReturn(100L);
        given(hashOps.size("user:trailing:stop:u")).willReturn(100L);
        given(hashOps.size("user:otoco:u")).willReturn(100L);
        assertBadRequest(() -> sut.checkAutoOrder("u", 70_000, 1), "자동주문");
        assertBadRequest(() -> sut.checkTrailingStop("u", 70_000, 1), "트레일링");
        assertBadRequest(() -> sut.checkOtoco("u", 70_000, 1, null, null), "OTOCO");
    }

    @Test
    @DisplayName("개수 확인 중 Redis 오류면 막지 않는다 (stock-server 처리는 그대로)")
    void redisFailure_allows() {
        given(hashOps.size("user:order:u")).willThrow(new QueryTimeoutException("down"));

        assertThatNoException().isThrownBy(() -> sut.checkOrder("u", 70_000, 1, true));
    }

    @Test
    @DisplayName("수량이 잘못되면 개수 확인(Redis)까지 가지 않는다")
    void invalidQuantity_noRedis() {
        assertBadRequest(() -> sut.checkTrailingStop("u", 70_000, null), "수량");
        verify(hashOps, never()).size(anyString());
    }
}
