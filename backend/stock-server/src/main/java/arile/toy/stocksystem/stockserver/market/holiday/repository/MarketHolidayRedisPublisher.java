package arile.toy.stocksystem.stockserver.market.holiday.repository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

/**
 * 휴장일 Redis 반영 (account-server HolidayRegistry 가 5분마다 읽음)
 * 원본은 DB(market_holidays) 하나: 추가·삭제는 DB 커밋 뒤에 반영하고,
 *            실패해도 MarketHolidaySyncJob 이 기동 때·10분마다 DB 전체로 다시 맞춤
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class MarketHolidayRedisPublisher {

    static final String KEY = "market:holidays";

    /** 지우고 다시 채우기를 한 번에 (중간 상태를 읽는 일이 없게) */
    static final RedisScript<Long> REPLACE_SCRIPT =
            new DefaultRedisScript<>(
                    "redis.call('DEL', KEYS[1]) "
                            + "for i = 1, #ARGV do redis.call('SADD', KEYS[1], ARGV[i]) end "
                            + "return #ARGV", Long.class);

    private final StringRedisTemplate redisTemplate;

    public void add(LocalDate date) {
        try {
            redisTemplate.opsForSet().add(KEY, date.toString());
        } catch (Exception e) {
            log.warn("휴장일 Redis 추가 실패. date={}", date, e);
        }
    }

    /** DB 의 휴장일 전체로 Redis 를 바꿈 (예외는 호출한 쪽에서 처리) */
    public void replaceAll(Collection<LocalDate> dates) {
        String[] values = dates.stream().map(LocalDate::toString).distinct().sorted().toArray(String[]::new);
        redisTemplate.execute(REPLACE_SCRIPT, List.of(KEY), (Object[]) values);
    }

    public void remove(LocalDate date) {
        try {
            redisTemplate.opsForSet().remove(KEY, date.toString());
        } catch (Exception e) {
            log.warn("휴장일 Redis 삭제 실패. date={}", date, e);
        }
    }
}
