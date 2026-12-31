package arile.toy.stocksystem.bffserver.stockinfo.scheduler;

import arile.toy.stocksystem.bffserver.market.holiday.service.HolidayCalendar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

@DisplayName("[Policy] 크롤링 주기 정책 테스트")
class CrawlSchedulePolicyTest {

    private HolidayCalendar holidayCalendar;
    private CrawlSchedulePolicy policy;

    @BeforeEach
    void setUp() {
        holidayCalendar = mock(HolidayCalendar.class);
        policy = new CrawlSchedulePolicy(holidayCalendar);
    }

    private static Instant kst(String localDateTime) {
        return LocalDateTime.parse(localDateTime).atZone(CrawlSchedulePolicy.KST).toInstant();
    }

    @Test
    @DisplayName("국내 지수: 거래일 08:30~20:00 은 10초(락 8초), 그 밖과 주말은 5분")
    void index() {
        assertThat(policy.indexLockTtl(kst("2026-12-23T08:30:00"))).isEqualTo(Duration.ofSeconds(8));
        assertThat(policy.indexLockTtl(kst("2026-12-23T19:59:59"))).isEqualTo(Duration.ofSeconds(8));
        assertThat(policy.indexLockTtl(kst("2026-12-23T20:00:00"))).isEqualTo(Duration.ofSeconds(298));
        assertThat(policy.indexLockTtl(kst("2026-12-23T03:00:00"))).isEqualTo(Duration.ofSeconds(298));
        assertThat(policy.indexLockTtl(kst("2026-12-26T10:00:00"))).isEqualTo(Duration.ofSeconds(298));   // 토요일
    }

    @Test
    @DisplayName("국내 지수: 휴장일은 장 시간에도 5분")
    void indexHoliday() {
        given(holidayCalendar.isHoliday(LocalDate.of(2026, 12, 31))).willReturn(true);

        assertThat(policy.isKrxActive(kst("2026-12-31T10:00:00"))).isFalse();
        assertThat(policy.indexLockTtl(kst("2026-12-31T10:00:00"))).isEqualTo(Duration.ofSeconds(298));
    }

    @Test
    @DisplayName("쉬는 동안의 락은 다음 시작 시각(거래일 08:30)을 넘기지 않는다 (최소 1초)")
    void indexCappedAtNextStart() {
        assertThat(policy.indexLockTtl(kst("2026-12-23T08:28:00"))).isEqualTo(Duration.ofSeconds(120));
        assertThat(policy.indexLockTtl(kst("2026-12-23T08:29:59.600"))).isEqualTo(Duration.ofSeconds(1));
        // 금요일 밤 → 다음 시작은 월요일 08:30 이라 그냥 5분
        assertThat(policy.indexLockTtl(kst("2026-12-25T23:58:00"))).isEqualTo(Duration.ofSeconds(298));
        // 다음 날이 휴장일이면 그다음 거래일 08:30 기준
        given(holidayCalendar.isHoliday(LocalDate.of(2026, 12, 31))).willReturn(true);
        assertThat(policy.indexLockTtl(kst("2026-12-31T08:28:00"))).isEqualTo(Duration.ofSeconds(298));
    }

    @Test
    @DisplayName("환율·세계 지수: 토 07:00 ~ 월 07:00 은 1시간, 그 밖은 10초, 주말 락은 월 07:00 을 넘기지 않는다")
    void global() {
        assertThat(policy.globalLockTtl(kst("2026-12-26T06:59:59"))).isEqualTo(Duration.ofSeconds(8));      // 토 새벽 (미국 금요일 장)
        assertThat(policy.globalLockTtl(kst("2026-12-26T07:00:00"))).isEqualTo(Duration.ofSeconds(3_598));
        assertThat(policy.globalLockTtl(kst("2026-12-27T15:00:00"))).isEqualTo(Duration.ofSeconds(3_598));  // 일요일
        assertThat(policy.globalLockTtl(kst("2026-12-28T06:30:00"))).isEqualTo(Duration.ofSeconds(1_800));  // 월 새벽 → 07:00 까지만
        assertThat(policy.globalLockTtl(kst("2026-12-28T07:00:00"))).isEqualTo(Duration.ofSeconds(8));
        assertThat(policy.globalLockTtl(kst("2026-12-23T03:00:00"))).isEqualTo(Duration.ofSeconds(8));      // 평일 밤
    }
}
