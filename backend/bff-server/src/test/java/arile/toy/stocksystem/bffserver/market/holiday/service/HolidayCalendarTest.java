package arile.toy.stocksystem.bffserver.market.holiday.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.LocalDate;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

@DisplayName("[Holiday] bff 휴장일 캐시 테스트")
class HolidayCalendarTest {

    @Test
    @DisplayName("Redis 의 휴장일을 읽어 두고, 읽지 못하면 마지막 목록을 유지한다 (잘못된 값은 건너뜀)")
    @SuppressWarnings("unchecked")
    void refresh() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        SetOperations<String, String> setOps = mock(SetOperations.class);
        given(redis.opsForSet()).willReturn(setOps);
        given(setOps.members(HolidayCalendar.KEY))
                .willReturn(Set.of("2026-12-31", "bad"))
                .willThrow(new QueryTimeoutException("down"));
        HolidayCalendar calendar = new HolidayCalendar(redis);

        calendar.init();
        assertThat(calendar.isHoliday(LocalDate.of(2026, 12, 31))).isTrue();
        assertThat(calendar.isHoliday(LocalDate.of(2026, 12, 30))).isFalse();

        calendar.refresh();
        assertThat(calendar.isHoliday(LocalDate.of(2026, 12, 31))).isTrue();
    }

    @Test
    @DisplayName("처음부터 읽지 못하면 휴장일이 없는 것으로 본다")
    void initialFailure() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        given(redis.opsForSet()).willThrow(new QueryTimeoutException("down"));
        HolidayCalendar calendar = new HolidayCalendar(redis);

        calendar.init();

        assertThat(calendar.isHoliday(LocalDate.of(2026, 12, 31))).isFalse();
    }
}
