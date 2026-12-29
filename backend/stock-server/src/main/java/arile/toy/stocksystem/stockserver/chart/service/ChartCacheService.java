package arile.toy.stocksystem.stockserver.chart.service;

import arile.toy.stocksystem.stockserver.chart.dto.MinuteCandle;
import arile.toy.stocksystem.stockserver.chart.repository.ChartSnapshotRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
@RequiredArgsConstructor
@Slf4j
public class ChartCacheService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HHmmss");

    /** 분봉 스냅샷 크기 */
    static final int MINUTE_SNAPSHOT_SIZE = 500;
    /** 증분 갱신 때 받는 양: 최신 1페이지(요청 1번) */
    static final int MINUTE_INCREMENT_COUNT = 1;

    private static final Comparator<MinuteCandle> MINUTE_ORDER =
            Comparator.comparing(MinuteCandle::date).thenComparing(MinuteCandle::time);

    private final StockChartService stockChartService;
    private final StockMinuteChartService stockMinuteChartService;
    private final ChartSnapshotRepository chartSnapshotRepository;

    /** 종목별 최근 분봉 스냅샷 (증분 병합 기준). 없으면(재기동·오류 뒤) 전체 재조회 */
    private final Map<String, List<MinuteCandle>> minuteSnapshots = new ConcurrentHashMap<>();

    public void refreshDailyChart(String stockCode) {
        long start = System.currentTimeMillis();
        log.info("일봉 캐시 갱신 시작. stockCode={}", stockCode);
        try {
            String to = LocalDate.now(KST).format(DATE_FORMAT);
            String from = LocalDate.now(KST).minusMonths(12).format(DATE_FORMAT);
            var candles = stockChartService.getDailyChart(stockCode, from, to);
            chartSnapshotRepository.saveDaily(stockCode, candles);
            log.info("일봉 캐시 갱신 완료. stockCode={}, count={}, elapsedMs={}",
                    stockCode, candles.size(), System.currentTimeMillis() - start);
        } catch (Exception e) {
            log.error("일봉 캐시 갱신 실패. stockCode={}, elapsedMs={}",
                    stockCode, System.currentTimeMillis() - start, e);
        }
    }

    /**
     * 분봉 증분 갱신
     * 매분 500개 전체(REST 약 5번)를 다시 받지 않고, 최신 1페이지만 조회(REST 1번)해 스냅샷 끝에 병합
     * (진행 중인 마지막 분봉은 새 값으로 덮어씀)
     * 스냅샷이 없거나(재기동·오류 뒤) 새 페이지와 겹치는 분봉이 없으면(장 시작·중간 공백) 전체 재조회
     */
    public void refreshMinuteChart(String stockCode) {
        long start = System.currentTimeMillis();
        log.info("분봉 캐시 갱신 시작. stockCode={}", stockCode);
        try {
            String date = LocalDate.now(KST).format(DATE_FORMAT);
            String hour = LocalTime.now(KST).format(TIME_FORMAT);

            List<MinuteCandle> current = minuteSnapshots.get(stockCode);
            List<MinuteCandle> candles = null;
            boolean incremental = false;
            if (current != null && !current.isEmpty()) {
                List<MinuteCandle> latest = stockMinuteChartService.getMinuteChart(
                        stockCode, date, hour, MINUTE_INCREMENT_COUNT);
                if (latest.isEmpty()) {
                    candles = current;   // 새로 받은 분봉 없음 → 그대로
                    incremental = true;
                } else if (overlaps(current, latest)) {
                    candles = merge(current, latest);
                    incremental = true;
                }
            }
            if (candles == null) {
                candles = stockMinuteChartService.getMinuteChart(stockCode, date, hour, MINUTE_SNAPSHOT_SIZE);
            }

            chartSnapshotRepository.saveMinute(stockCode, candles);
            minuteSnapshots.put(stockCode, candles);
            log.info("분봉 캐시 갱신 완료. stockCode={}, mode={}, count={}, elapsedMs={}",
                    stockCode, incremental ? "incremental" : "full", candles.size(), System.currentTimeMillis() - start);
        } catch (Exception e) {
            minuteSnapshots.remove(stockCode);   // 오류 뒤에는 전체 재조회
            log.error("분봉 캐시 갱신 실패. stockCode={}, elapsedMs={}",
                    stockCode, System.currentTimeMillis() - start, e);
        }
    }

    /** 새로 받은 분봉 중 가장 오래된 것이 스냅샷의 마지막 분봉 이전(같음 포함)이면 이어 붙일 수 있음 */
    static boolean overlaps(List<MinuteCandle> current, List<MinuteCandle> latest) {
        MinuteCandle newestCurrent = current.get(current.size() - 1);
        MinuteCandle oldestLatest = latest.stream().min(MINUTE_ORDER).orElseThrow();
        return MINUTE_ORDER.compare(oldestLatest, newestCurrent) <= 0;
    }

    /** 같은 분(날짜+시각)은 새 값으로 덮어쓰고, 시각순으로 최근 500개만 */
    static List<MinuteCandle> merge(List<MinuteCandle> current, List<MinuteCandle> latest) {
        Map<String, MinuteCandle> byMinute = new LinkedHashMap<>();
        current.forEach(c -> byMinute.put(c.date() + c.time(), c));
        latest.forEach(c -> byMinute.put(c.date() + c.time(), c));
        List<MinuteCandle> sorted = byMinute.values().stream().sorted(MINUTE_ORDER).toList();
        return sorted.size() <= MINUTE_SNAPSHOT_SIZE
                ? sorted
                : sorted.subList(sorted.size() - MINUTE_SNAPSHOT_SIZE, sorted.size());
    }
}
