package arile.toy.stocksystem.bffserver.market.holiday.service;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.Set;

/**
 * 국내 휴장일 (stock-server 가 원본으로 관리하는 Redis Set "market:holidays" 를 5분마다 읽어 둠)
 * 읽지 못하면 마지막으로 읽은 목록을 그대로 씀 (처음부터 못 읽으면 휴장일이 없는 것으로 봄)
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HolidayCalendar {

    static final String KEY = "market:holidays";

    private final StringRedisTemplate redisTemplate;

    private volatile Set<LocalDate> holidays = Set.of();

    @PostConstruct
    public void init() {
        refresh();
    }

    @Scheduled(initialDelay = 300_000L, fixedDelay = 300_000L)
    public void refresh() {
        try {
            Set<String> raw = redisTemplate.opsForSet().members(KEY);
            if (raw == null) {
                return;
            }
            Set<LocalDate> parsed = new HashSet<>();
            for (String value : raw) {
                try {
                    parsed.add(LocalDate.parse(value));
                } catch (DateTimeParseException e) {
                    log.warn("Unknown holiday value. value={}", value);
                }
            }
            holidays = Set.copyOf(parsed);
        } catch (RuntimeException e) {
            log.warn("Holiday calendar refresh failed. Keeping the last list.", e);
        }
    }

    public boolean isHoliday(LocalDate date) {
        return holidays.contains(date);
    }
}
