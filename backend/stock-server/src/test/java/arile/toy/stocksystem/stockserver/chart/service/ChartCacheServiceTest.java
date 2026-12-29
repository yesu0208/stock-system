package arile.toy.stocksystem.stockserver.chart.service;

import arile.toy.stocksystem.stockserver.chart.dto.CandleData;
import arile.toy.stocksystem.stockserver.chart.dto.MinuteCandle;
import arile.toy.stocksystem.stockserver.chart.repository.ChartSnapshotRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.BDDMockito.*;

@DisplayName("[Service] 차트 캐시 갱신 테스트")
@ExtendWith(MockitoExtension.class)
class ChartCacheServiceTest {

    @InjectMocks private ChartCacheService sut;
    @Mock private StockChartService stockChartService;
    @Mock private StockMinuteChartService stockMinuteChartService;
    @Mock private ChartSnapshotRepository chartSnapshotRepository;

    @DisplayName("일봉은 한국 날짜 기준 최근 12개월, 분봉은 현재 시각부터 500개를 조회해 캐시에 저장한다")
    @Test
    void whenRefreshing_thenFetchesAndSaves() {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        DateTimeFormatter f = DateTimeFormatter.ofPattern("yyyyMMdd");
        List<CandleData> daily = List.of(new CandleData("20260925", 1, 1, 1, 1, 1));
        List<MinuteCandle> minute = List.of(new MinuteCandle("20260925", "093000", 1, 1, 1, 1, 1));
        given(stockChartService.getDailyChart("005930", today.minusMonths(12).format(f), today.format(f))).willReturn(daily);
        given(stockMinuteChartService.getMinuteChart(eq("005930"), eq(today.format(f)), anyString(), eq(500))).willReturn(minute);

        sut.refreshDailyChart("005930");
        sut.refreshMinuteChart("005930");

        then(chartSnapshotRepository).should().saveDaily("005930", daily);
        then(chartSnapshotRepository).should().saveMinute("005930", minute);
    }

    @DisplayName("조회가 실패해도 예외를 던지지 않고 캐시를 건드리지 않는다")
    @Test
    void givenFetchFails_whenRefreshing_thenSwallows() {
        given(stockChartService.getDailyChart(anyString(), anyString(), anyString())).willThrow(new IllegalStateException("down"));
        given(stockMinuteChartService.getMinuteChart(anyString(), anyString(), anyString(), anyInt()))
                .willThrow(new IllegalStateException("down"));

        assertThatNoException().isThrownBy(() -> {
            sut.refreshDailyChart("005930");
            sut.refreshMinuteChart("005930");
        });
        then(chartSnapshotRepository).shouldHaveNoInteractions();
    }
    // ===================== 분봉 증분 갱신 =====================

    private static MinuteCandle candle(String date, String time, long close) {
        return new MinuteCandle(date, time, close, close, close, close, 1);
    }

    @DisplayName("첫 갱신은 전체(500개), 이후에는 최신 1페이지만 받아 끝에 병합한다 (진행 중인 분봉은 새 값으로)")
    @Test
    void givenSnapshot_whenRefreshing_thenIncremental() {
        List<MinuteCandle> full = List.of(candle("20260925", "093000", 100), candle("20260925", "093100", 101));
        List<MinuteCandle> latest = List.of(candle("20260925", "093100", 105), candle("20260925", "093200", 106));
        given(stockMinuteChartService.getMinuteChart(eq("005930"), anyString(), anyString(), eq(500))).willReturn(full);
        given(stockMinuteChartService.getMinuteChart(eq("005930"), anyString(), anyString(), eq(1))).willReturn(latest);

        sut.refreshMinuteChart("005930");
        sut.refreshMinuteChart("005930");

        then(stockMinuteChartService).should(times(1)).getMinuteChart(eq("005930"), anyString(), anyString(), eq(500));
        then(chartSnapshotRepository).should().saveMinute("005930", List.of(
                candle("20260925", "093000", 100), candle("20260925", "093100", 105), candle("20260925", "093200", 106)));
    }

    @DisplayName("새 페이지와 겹치는 분봉이 없으면(장 시작·중간 공백) 전체를 다시 받는다")
    @Test
    void givenGap_whenRefreshing_thenFull() {
        List<MinuteCandle> yesterday = List.of(candle("20260924", "153000", 100));
        List<MinuteCandle> today = List.of(candle("20260925", "090000", 110), candle("20260925", "090100", 111));
        given(stockMinuteChartService.getMinuteChart(eq("005930"), anyString(), anyString(), eq(500)))
                .willReturn(yesterday, today);
        given(stockMinuteChartService.getMinuteChart(eq("005930"), anyString(), anyString(), eq(1))).willReturn(today);

        sut.refreshMinuteChart("005930");
        sut.refreshMinuteChart("005930");

        then(stockMinuteChartService).should(times(2)).getMinuteChart(eq("005930"), anyString(), anyString(), eq(500));
        then(chartSnapshotRepository).should().saveMinute("005930", today);
    }

    @DisplayName("갱신이 실패하면 다음 갱신은 전체 재조회한다")
    @Test
    void givenFailure_whenRefreshingAgain_thenFull() {
        List<MinuteCandle> full = List.of(candle("20260925", "093000", 100));
        given(stockMinuteChartService.getMinuteChart(eq("005930"), anyString(), anyString(), eq(500))).willReturn(full);
        given(stockMinuteChartService.getMinuteChart(eq("005930"), anyString(), anyString(), eq(1)))
                .willThrow(new IllegalStateException("down"));

        sut.refreshMinuteChart("005930");   // 전체
        sut.refreshMinuteChart("005930");   // 증분 실패 → 스냅샷 버림
        sut.refreshMinuteChart("005930");   // 전체

        then(stockMinuteChartService).should(times(2)).getMinuteChart(eq("005930"), anyString(), anyString(), eq(500));
    }

    @DisplayName("병합은 같은 분을 새 값으로 덮고 시각순으로 최근 500개만 남긴다")
    @Test
    void mergeKeepsLatest500() {
        List<MinuteCandle> current = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            current.add(candle("20260925", String.format("%06d", i), i));
        }
        List<MinuteCandle> merged = ChartCacheService.merge(current,
                List.of(candle("20260925", String.format("%06d", 499), 999), candle("20260925", String.format("%06d", 500), 1000)));

        assertThat(merged).hasSize(500);
        assertThat(merged.get(0).time()).isEqualTo(String.format("%06d", 1));
        assertThat(merged.get(498).close()).isEqualTo(999);
        assertThat(merged.get(499).close()).isEqualTo(1000);
        assertThat(ChartCacheService.overlaps(List.of(candle("20260925", "093000", 1)),
                List.of(candle("20260925", "093100", 1)))).isFalse();
    }
}
