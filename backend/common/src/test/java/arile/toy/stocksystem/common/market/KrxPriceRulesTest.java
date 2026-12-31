package arile.toy.stocksystem.common.market;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("[Market] KRX 호가 단위·가격제한폭 테스트")
class KrxPriceRulesTest {

    @ParameterizedTest(name = "{0}원 → 호가 단위 {1}")
    @CsvSource({"1999,1", "2000,5", "4995,5", "5000,10", "19990,10", "20000,50", "49950,50",
            "50000,100", "199900,100", "200000,500", "499500,500", "500000,1000", "1000000,1000"})
    void tickSize(int price, int tick) {
        assertThat(KrxPriceRules.tickSize(price)).isEqualTo(tick);
    }

    @ParameterizedTest(name = "{0}원 호가 단위 맞음={1}")
    @CsvSource({"1999,true", "2003,false", "2005,true", "70100,true", "70150,false", "200500,true",
            "200700,false", "501000,true", "500500,false", "0,false", "-5,false"})
    void isOnTick(int price, boolean onTick) {
        assertThat(KrxPriceRules.isOnTick(price)).isEqualTo(onTick);
    }

    @ParameterizedTest(name = "기준가 {0} → 하한가 {1}, 상한가 {2}")
    @CsvSource({
            "10000,7000,13000",
            "1999,1400,2595",      // 1999 × 1.3 = 2598.7 → 2598 → 5원 단위 내림 2595
            "70000,49000,91000",
            "38650,27100,50200",   // 하한 27055 → 50원 단위 올림 27100, 상한 50245 → 100원 단위 내림 50200
            "1,1,1"
    })
    void limits(int base, int lower, int upper) {
        assertThat(KrxPriceRules.lowerLimit(base)).isEqualTo(lower);
        assertThat(KrxPriceRules.upperLimit(base)).isEqualTo(upper);
        assertThat(KrxPriceRules.isOnTick(KrxPriceRules.lowerLimit(base))).isTrue();
        assertThat(KrxPriceRules.isOnTick(KrxPriceRules.upperLimit(base))).isTrue();
    }

    @Test
    @DisplayName("가격제한폭 안·밖 판단")
    void withinLimits() {
        assertThat(KrxPriceRules.withinLimits(13000, 10000)).isTrue();
        assertThat(KrxPriceRules.withinLimits(13010, 10000)).isFalse();
        assertThat(KrxPriceRules.withinLimits(7000, 10000)).isTrue();
        assertThat(KrxPriceRules.withinLimits(6990, 10000)).isFalse();
    }

    @Test
    @DisplayName("내림·올림·반올림은 호가 단위에 맞춘다")
    void rounding() {
        assertThat(KrxPriceRules.floorToTick(70_150)).isEqualTo(70_100);
        assertThat(KrxPriceRules.ceilToTick(70_150)).isEqualTo(70_200);
        assertThat(KrxPriceRules.snapToTick(70_149)).isEqualTo(70_100);
        assertThat(KrxPriceRules.snapToTick(2_003)).isEqualTo(2_005);
    }
}
