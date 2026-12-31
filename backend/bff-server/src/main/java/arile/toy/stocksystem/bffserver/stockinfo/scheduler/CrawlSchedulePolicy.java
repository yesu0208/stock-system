package arile.toy.stocksystem.bffserver.stockinfo.scheduler;

import arile.toy.stocksystem.bffserver.market.holiday.service.HolidayCalendar;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;

/**
 * 외부 크롤링 주기 정책
 *  - 국내 지수: 거래일(평일·휴장일 아님) 08:30~20:00(장전·정규장·애프터마켓)만 10초, 그 밖에는 5분
 *  - 환율·세계 지수: 평일은 10초(24시간 거래), 주말(토 07:00 ~ 월 07:00)은 1시간 (마지막 값 유지용)
 * 주기는 Redis 락의 유지 시간으로 맞춤 (락이 살아 있는 동안 다른 실행은 건너뜀 → 여러 인스턴스여도 같은 주기)
 * 쉬는 동안의 락은 다음 활동 시작 시각을 넘기지 않게 자름 (08:28 에 5분 락을 잡아 08:33 까지 갱신이 밀리지 않게)
 */
@Component
@RequiredArgsConstructor
public class CrawlSchedulePolicy {

    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    static final LocalTime KRX_START = LocalTime.of(8, 30);
    static final LocalTime KRX_END = LocalTime.of(20, 0);
    static final LocalTime WEEKEND_BOUNDARY = LocalTime.of(7, 0);

    static final Duration ACTIVE_LOCK_TTL = Duration.ofSeconds(8);           // 10초 주기보다 짧게
    static final Duration INDEX_IDLE_LOCK_TTL = Duration.ofMinutes(5).minusSeconds(2);
    static final Duration GLOBAL_WEEKEND_LOCK_TTL = Duration.ofHours(1).minusSeconds(2);
    static final Duration MIN_LOCK_TTL = Duration.ofSeconds(1);

    private final HolidayCalendar holidayCalendar;

    /** 국내 장이 열려 있을 수 있는 시간 (거래일 08:30~20:00) */
    public boolean isKrxActive(Instant now) {
        ZonedDateTime kst = now.atZone(KST);
        LocalTime time = kst.toLocalTime();
        return isKrxTradingDay(kst.toLocalDate()) && !time.isBefore(KRX_START) && time.isBefore(KRX_END);
    }

    /** 세계 시장이 모두 닫힌 주말 (토 07:00 ~ 월 07:00 한국 시간) */
    public boolean isGlobalWeekend(Instant now) {
        ZonedDateTime kst = now.atZone(KST);
        DayOfWeek day = kst.getDayOfWeek();
        LocalTime time = kst.toLocalTime();
        return (day == DayOfWeek.SATURDAY && !time.isBefore(WEEKEND_BOUNDARY))
                || day == DayOfWeek.SUNDAY
                || (day == DayOfWeek.MONDAY && time.isBefore(WEEKEND_BOUNDARY));
    }

    public Duration indexLockTtl(Instant now) {
        if (isKrxActive(now)) {
            return ACTIVE_LOCK_TTL;
        }
        return capped(INDEX_IDLE_LOCK_TTL, Duration.between(now, nextKrxStart(now)));
    }

    public Duration globalLockTtl(Instant now) {
        if (!isGlobalWeekend(now)) {
            return ACTIVE_LOCK_TTL;
        }
        return capped(GLOBAL_WEEKEND_LOCK_TTL, Duration.between(now, weekendEnd(now)));
    }

    private boolean isKrxTradingDay(LocalDate date) {
        DayOfWeek day = date.getDayOfWeek();
        return day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY && !holidayCalendar.isHoliday(date);
    }

    /** 다음 국내 지수 10초 주기 시작 (오늘 08:30 전이면 오늘, 아니면 다음 거래일 08:30) */
    private Instant nextKrxStart(Instant now) {
        ZonedDateTime kst = now.atZone(KST);
        LocalDate date = kst.toLocalDate();
        if (!kst.toLocalTime().isBefore(KRX_START) || !isKrxTradingDay(date)) {
            date = date.plusDays(1);
            for (int i = 0; i < 31 && !isKrxTradingDay(date); i++) {
                date = date.plusDays(1);
            }
        }
        return date.atTime(KRX_START).atZone(KST).toInstant();
    }

    /** 주말 1시간 주기가 끝나는 월요일 07:00 */
    private static Instant weekendEnd(Instant now) {
        ZonedDateTime kst = now.atZone(KST);
        LocalDate monday = kst.toLocalDate().with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
        return monday.atTime(WEEKEND_BOUNDARY).atZone(KST).toInstant();
    }

    /** 쉬는 주기의 락을 다음 시작 시각까지만 (최소 1초) */
    private static Duration capped(Duration idle, Duration untilStart) {
        Duration ttl = untilStart.compareTo(idle) < 0 ? untilStart : idle;
        return ttl.compareTo(MIN_LOCK_TTL) < 0 ? MIN_LOCK_TTL : ttl;
    }
}
