package arile.toy.stocksystem.common.trade;

/**
 * 거래 비용 규칙 한 곳 (account·stock·bff·화면이 모두 이 값을 씀)
 *  - 수수료: 체결 금액의 0.015% (매수·매도 모두)
 *  - 매도 세금: 체결 금액의 0.20% (2026년: 코스피 증권거래세 0.05% + 농어촌특별세 0.15%, 코스닥 증권거래세 0.20%)
 *  - 원 미만 절사(내림), 정수 연산 (실제 증권사와 같음)
 * 내림은 나눠도 합이 늘지 않음: floor(a) + floor(b) ≤ floor(a + b) → 부분 체결 수수료 합 ≤ 예약 수수료
 */
public final class TradingCosts {

    /** 수수료율 = 15 / 100,000 (0.015%) */
    public static final long FEE_NUMERATOR = 15L;
    public static final long FEE_DENOMINATOR = 100_000L;

    /** 매도 세율 = 20 / 10,000 (0.20%) */
    public static final long SELL_TAX_NUMERATOR = 20L;
    public static final long SELL_TAX_DENOMINATOR = 10_000L;

    /** 화면 표시·안내용 소수 비율 (계산에는 쓰지 않음) */
    public static final double FEE_RATE = (double) FEE_NUMERATOR / FEE_DENOMINATOR;
    public static final double SELL_TAX_RATE = (double) SELL_TAX_NUMERATOR / SELL_TAX_DENOMINATOR;

    private TradingCosts() {
    }

    /** 수수료 (원 미만 절사) */
    public static long fee(long amount) {
        return amount <= 0 ? 0L : Math.multiplyExact(amount, FEE_NUMERATOR) / FEE_DENOMINATOR;
    }

    /** 매도 세금 (원 미만 절사) */
    public static long sellTax(long amount) {
        return amount <= 0 ? 0L : Math.multiplyExact(amount, SELL_TAX_NUMERATOR) / SELL_TAX_DENOMINATOR;
    }

    /** 매도 비용 = 수수료 + 세금 (각각 절사) */
    public static long sellCost(long amount) {
        return fee(amount) + sellTax(amount);
    }
}
