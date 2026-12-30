package arile.toy.stocksystem.stockserver.chart.repository;

import arile.toy.stocksystem.stockserver.chart.dto.CandleData;
import arile.toy.stocksystem.stockserver.chart.dto.MinuteCandle;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.util.List;

@Repository
@RequiredArgsConstructor
@Slf4j
public class ChartSnapshotRepository {

    private static final String DAILY_PREFIX = "chart:daily:";
    private static final String MINUTE_PREFIX = "chart:minute:";
    private static final Duration TTL = Duration.ofHours(12);
    // 일봉은 장 마감 뒤에만 갱신, 실패하면 예전 값을 그대로 둠 → 외부 API 가 며칠 연속 실패해도 비지 않게 7일
    static final Duration DAILY_TTL = Duration.ofDays(7);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public void saveDaily(String stockCode, List<CandleData> candles) {
        try {
            redisTemplate.opsForValue().set(
                    DAILY_PREFIX + stockCode, objectMapper.writeValueAsString(candles), DAILY_TTL);
        } catch (Exception e) {
            log.warn("일봉 캐시 저장 실패. stockCode={}", stockCode, e);
        }
    }

    public void saveMinute(String stockCode, List<MinuteCandle> candles) {
        try {
            redisTemplate.opsForValue().set(
                    MINUTE_PREFIX + stockCode, objectMapper.writeValueAsString(candles), TTL);
        } catch (Exception e) {
            log.warn("분봉 캐시 저장 실패. stockCode={}", stockCode, e);
        }
    }

    /**
     * 일봉 캐시 읽기 (기준가 계산용: 오늘 틱이 아직 없을 때 전 거래일 종가)
     * 없거나 깨져 있으면 빈 목록
     */
    public List<CandleData> findDaily(String stockCode) {
        try {
            String json = redisTemplate.opsForValue().get(DAILY_PREFIX + stockCode);
            if (json == null || json.isBlank()) {
                return List.of();
            }
            return List.of(objectMapper.readValue(json, CandleData[].class));
        } catch (Exception e) {
            log.warn("일봉 캐시 읽기 실패. stockCode={}", stockCode, e);
            return List.of();
        }
    }
}
