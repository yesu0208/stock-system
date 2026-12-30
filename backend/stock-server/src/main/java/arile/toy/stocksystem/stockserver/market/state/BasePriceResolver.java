package arile.toy.stocksystem.stockserver.market.state;

import arile.toy.stocksystem.stockserver.chart.dto.CandleData;
import arile.toy.stocksystem.stockserver.chart.repository.ChartSnapshotRepository;
import arile.toy.stocksystem.stockserver.common.time.MarketDay;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 오늘의 기준가 (가격제한폭 ±30% 의 기준)
 * 1) 오늘 영업일 체결 틱이 있으면 그 틱의 기준가(현재가 − 전일 대비): 거래소가 배당락 등으로 조정한 값까지 반영
 * 2) 체결 틱이 아직 없으면(개장 동시호가 중) 오늘 08:30 이후 받은 호가 틱의 기준가(예상 체결가 − 예상 체결 전일 대비)
 * 3) 둘 다 없으면(장 시작 전·재기동 직후) 일봉 캐시에서 오늘보다 앞선 마지막 거래일의 종가
 * 4) 모두 없으면 비어 있음 → 가격제한폭 검사를 건너뜀(호가 단위만 검사), 시장가는 거절
 */
@Component
@RequiredArgsConstructor
public class BasePriceResolver {

    private static final DateTimeFormatter BASIC_DATE = DateTimeFormatter.BASIC_ISO_DATE;

    private final StockTradingState stockTradingState;
    private final ChartSnapshotRepository chartSnapshotRepository;

    Clock clock = Clock.systemUTC();

    public Optional<Integer> resolve(String stockCode) {
        LocalDate today = MarketDay.today(clock);
        Optional<Integer> fromTick = stockTradingState.tickBasePrice(stockCode, today);
        if (fromTick.isPresent()) {
            return fromTick;
        }
        String todayText = today.format(BASIC_DATE);
        List<CandleData> daily = chartSnapshotRepository.findDaily(stockCode);
        return daily.stream()
                .filter(c -> c.date() != null && c.date().compareTo(todayText) < 0 && c.close() > 0)
                .max(Comparator.comparing(CandleData::date))
                .map(c -> (int) c.close());
    }
}
