package arile.toy.stocksystem.common.trade;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("[Trade] 거래 비용 규칙 테스트")
class TradingCostsTest {

    @Test
    @DisplayName("수수료 0.015%, 매도 세금 0.20%, 원 미만 절사")
    void rates() {
        assertThat(TradingCosts.fee(1_000_000)).isEqualTo(150);
        assertThat(TradingCosts.fee(9_999)).isEqualTo(1);          // 1.49985 → 1
        assertThat(TradingCosts.fee(6_666)).isZero();             // 0.9999 → 0 (반올림이면 1)
        assertThat(TradingCosts.sellTax(1_000_000)).isEqualTo(2_000);
        assertThat(TradingCosts.sellTax(499)).isZero();           // 0.998 → 0
        assertThat(TradingCosts.sellCost(1_000_000)).isEqualTo(2_150);
        assertThat(TradingCosts.FEE_RATE).isEqualTo(0.00015);
        assertThat(TradingCosts.SELL_TAX_RATE).isEqualTo(0.002);
    }

    @Test
    @DisplayName("0 이하 금액은 0")
    void nonPositive() {
        assertThat(TradingCosts.fee(0)).isZero();
        assertThat(TradingCosts.fee(-100)).isZero();
        assertThat(TradingCosts.sellTax(-1)).isZero();
    }

    @Test
    @DisplayName("나눠 체결한 수수료의 합은 한 번에 계산한 값을 넘지 않는다")
    void splitNeverExceedsTotal() {
        long price = 3_333;
        for (int total = 1; total <= 200; total++) {
            long whole = TradingCosts.fee(price * total);
            long sum = 0;
            for (int i = 0; i < total; i++) {
                sum += TradingCosts.fee(price);
            }
            assertThat(sum).isLessThanOrEqualTo(whole);
        }
    }

    @Test
    @DisplayName("곱셈이 넘치면 조용히 틀리지 않고 예외")
    void overflow() {
        assertThatThrownBy(() -> TradingCosts.fee(Long.MAX_VALUE)).isInstanceOf(ArithmeticException.class);
    }
}
