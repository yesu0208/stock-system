package arile.toy.stocksystem.stockserver.common.time;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 거래일 기준 시각 (한국 시간)
 * 주문·자동주문·트레일링 스탑·OTOCO 는 모두 당일 유효(장 마감 때 정리)이므로,
 * '오늘 0시(KST) 이전에 접수된 열린 항목'은 마감 정리가 실패하고 남은 것이다.
 */
public final class MarketDay {

    public static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private MarketDay() {
    }

    public static LocalDate today(Clock clock) {
        return LocalDate.now(clock.withZone(KST));
    }

    /** 오늘 0시(KST)의 시각 */
    public static Instant startOfToday(Clock clock) {
        return today(clock).atStartOfDay(KST).toInstant();
    }

    public static Instant startOfToday() {
        return startOfToday(Clock.systemUTC());
    }
}
