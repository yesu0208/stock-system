package arile.toy.stocksystem.common.market;

/**
 * 한국거래소(KRX) 주식 호가 단위·가격제한폭 규칙 — bff(1차 검사)·stock-server(최종 검사)가 함께 씀
 *
 * 호가 단위: 2023-01-25 시행 유가증권·코스닥 단일 호가가격단위 (ETF·ETN 은 별도 — 이 시스템의 거래 종목에는 없음)
 *   ~2,000원 미만 1 / ~5,000 5 / ~20,000 10 / ~50,000 50 / ~200,000 100 / ~500,000 500 / 그 이상 1,000
 * 가격제한폭: 기준가(보통 전일 종가) ± 30%, 호가 단위 안쪽으로 맞춤 (상한가는 내림, 하한가는 올림)
 * bff·stock-server 가 같은 규칙을 쓰도록 공통 모듈에 둠 (stock-server TickSizeCalculator 는 이 클래스에 위임)
 */
public final class KrxPriceRules {

    /** 가격제한폭 30% */
    public static final double PRICE_LIMIT_RATE = 0.30;

    private KrxPriceRules() {
    }

    public static int tickSize(int price) {
        if (price < 2_000) return 1;
        if (price < 5_000) return 5;
        if (price < 20_000) return 10;
        if (price < 50_000) return 50;
        if (price < 200_000) return 100;
        if (price < 500_000) return 500;
        return 1_000;
    }

    public static int tickBaseline(int price) {
        if (price < 2_000) return 0;
        if (price < 5_000) return 2_000;
        if (price < 20_000) return 5_000;
        if (price < 50_000) return 20_000;
        if (price < 200_000) return 50_000;
        if (price < 500_000) return 200_000;
        return 500_000;
    }

    /** 호가 단위에 맞는 가격인지 (구간 시작값이 모두 그 구간 호가 단위의 배수라 나머지로 판단 가능) */
    public static boolean isOnTick(int price) {
        return price > 0 && price % tickSize(price) == 0;
    }

    /** 가장 가까운 호가 단위로 반올림 */
    public static int snapToTick(int price) {
        int clamped = Math.max(0, price);
        int tick = tickSize(clamped);
        int baseline = tickBaseline(clamped);
        int offset = Math.round((float) (clamped - baseline) / tick) * tick;
        return Math.max(0, baseline + offset);
    }

    /** 호가 단위로 올림 */
    public static int ceilToTick(int price) {
        int clamped = Math.max(0, price);
        int tick = tickSize(clamped);
        int baseline = tickBaseline(clamped);
        int offset = (int) Math.ceil((double) (clamped - baseline) / tick) * tick;
        return Math.max(0, baseline + offset);
    }

    /** 호가 단위로 내림 */
    public static int floorToTick(int price) {
        int clamped = Math.max(0, price);
        int tick = tickSize(clamped);
        int baseline = tickBaseline(clamped);
        int offset = (int) Math.floor((double) (clamped - baseline) / tick) * tick;
        return Math.max(0, baseline + offset);
    }

    /** 상한가: 기준가 × 1.3 을 호가 단위로 내림 */
    public static int upperLimit(int basePrice) {
        return floorToTick((int) Math.floor(basePrice * (1 + PRICE_LIMIT_RATE)));
    }

    /** 하한가: 기준가 × 0.7 을 호가 단위로 올림 (최소 1원) */
    public static int lowerLimit(int basePrice) {
        return Math.max(1, ceilToTick((int) Math.ceil(basePrice * (1 - PRICE_LIMIT_RATE))));
    }

    /** 기준가 기준 가격제한폭 안인지 */
    public static boolean withinLimits(int price, int basePrice) {
        return price >= lowerLimit(basePrice) && price <= upperLimit(basePrice);
    }
}
