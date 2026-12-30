package arile.toy.stocksystem.bffserver.market.halt;

import arile.toy.stocksystem.bffserver.market.halt.TradingHaltAdminService.TradingStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@DisplayName("[Service] 긴급 주문 차단 스위치·거래 상태 테스트")
class TradingHaltAdminServiceTest {

    private StringRedisTemplate redis;
    private ValueOperations<String, String> ops;
    private TradingHaltAdminService sut;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        ops = mock(ValueOperations.class);
        given(redis.opsForValue()).willReturn(ops);
        sut = new TradingHaltAdminService(redis);
    }

    private static final List<String> KEYS = List.of(
            "trading:halt:all", "trading:halt:005930", "trading:exchange-halt:005930", "trading:vi:005930");

    @Test
    @DisplayName("전체·종목 차단은 stock-server 가 읽는 키를 쓰고, 해제는 지운다")
    void setHalted() {
        sut.setHalted(null, true);
        sut.setHalted("005930", true);
        sut.setHalted("005930", false);

        verify(ops).set("trading:halt:all", "1");
        verify(ops).set("trading:halt:005930", "1");
        verify(redis).delete("trading:halt:005930");
    }

    @Test
    @DisplayName("상태: 차단(관리자·거래소) > VI > 정상")
    void status() {
        given(ops.multiGet(KEYS)).willReturn(Arrays.asList(null, null, null, null));
        assertThat(sut.status("005930")).isEqualTo(TradingStatus.NORMAL);

        given(ops.multiGet(KEYS)).willReturn(Arrays.asList(null, null, null, "1"));
        assertThat(sut.status("005930")).isEqualTo(TradingStatus.VI);

        given(ops.multiGet(KEYS)).willReturn(Arrays.asList("1", null, null, "1"));
        assertThat(sut.status("005930")).isEqualTo(TradingStatus.HALTED);

        given(ops.multiGet(KEYS)).willReturn(Arrays.asList("0", null, "1", null));
        assertThat(sut.status("005930")).isEqualTo(TradingStatus.HALTED);

        given(ops.multiGet(KEYS)).willReturn(Arrays.asList("false", "0", null, null));
        assertThat(sut.status("005930")).isEqualTo(TradingStatus.NORMAL);
    }

    @Test
    @DisplayName("전체 차단 여부")
    void allHalted() {
        given(ops.get("trading:halt:all")).willReturn("1");
        assertThat(sut.isAllHalted()).isTrue();

        given(ops.get("trading:halt:all")).willReturn(null);
        assertThat(sut.isAllHalted()).isFalse();
    }
}
