package arile.toy.stocksystem.stockserver.chart.scheduler;

import arile.toy.stocksystem.stockserver.chart.service.ChartCacheService;
import arile.toy.stocksystem.stockserver.external.stock.manager.ExternalStockProperties;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ChartCacheScheduler {

    private final ExternalStockProperties stockProperties;
    private final ChartCacheService chartCacheService;

    @PostConstruct
    public void initialFill() {
        stockProperties.getOpen().forEach(chartCacheService::refreshDailyChart);
        stockProperties.getOpen().forEach(chartCacheService::refreshMinuteChart);
    }

    @Scheduled(cron = "30 * 9-14 * * MON-FRI", zone = "Asia/Seoul")
    public void refreshMinuteChartsMorningToAfternoon() {
        refreshMinuteCharts();
    }

    @Scheduled(cron = "30 0-30 15 * * MON-FRI", zone = "Asia/Seoul")
    public void refreshMinuteChartsClosingWindow() {
        refreshMinuteCharts();
    }

    private void refreshMinuteCharts() {
        stockProperties.getOpen().forEach(chartCacheService::refreshMinuteChart);
    }

    /**
     * 일봉은 장 마감 뒤 하루 1번 (18:40 은 15:40 실패 대비 재시도)
     * 오늘 일봉은 시세 틱으로 실시간 생성(LiveDailyCandleService)되므로 캐시는 지난 일봉만 있으면 됨
     * 주말·연휴에도 매일 실행해 TTL 을 다시 채움 + 캐시 TTL 7일 (갱신이 며칠 연속 실패해도 비지 않게)
     */
    @Scheduled(cron = "0 40 15,18 * * *", zone = "Asia/Seoul")
    public void refreshDailyCharts() {
        stockProperties.getOpen().forEach(chartCacheService::refreshDailyChart);
    }
}
