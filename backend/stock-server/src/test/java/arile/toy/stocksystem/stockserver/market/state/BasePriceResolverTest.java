package arile.toy.stocksystem.stockserver.market.state;

import arile.toy.stocksystem.stockserver.chart.dto.CandleData;
import arile.toy.stocksystem.stockserver.chart.repository.ChartSnapshotRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

@DisplayName("[State] 기준가 결정 테스트")
class BasePriceResolverTest {

    private StockTradingState state;
    private ChartSnapshotRepository chartRepository;
    private BasePriceResolver sut;

    @BeforeEach
    void setUp() {
        state = mock(StockTradingState.class);
        chartRepository = mock(ChartSnapshotRepository.class);
        sut = new BasePriceResolver(state, chartRepository);
        sut.clock = Clock.fixed(Instant.parse("2026-12-24T00:00:00Z"), ZoneOffset.UTC);   // 한국 12-24 09:00
    }

    @Test
    @DisplayName("오늘 틱 기준가가 있으면 그것을 쓴다")
    void fromTick() {
        given(state.tickBasePrice("005930", LocalDate.of(2026, 12, 24))).willReturn(Optional.of(69_000));

        assertThat(sut.resolve("005930")).contains(69_000);
    }

    @Test
    @DisplayName("오늘 틱이 없으면 일봉 캐시에서 오늘보다 앞선 마지막 거래일 종가 (오늘 일봉은 제외)")
    void fromDailyChart() {
        given(state.tickBasePrice("005930", LocalDate.of(2026, 12, 24))).willReturn(Optional.empty());
        given(chartRepository.findDaily("005930")).willReturn(List.of(
                new CandleData("20261222", 1, 1, 1, 68_000, 1),
                new CandleData("20261224", 1, 1, 1, 99_000, 1),
                new CandleData("20261223", 1, 1, 1, 68_500, 1)));

        assertThat(sut.resolve("005930")).contains(68_500);
    }

    @Test
    @DisplayName("둘 다 없으면 비어 있다")
    void none() {
        given(state.tickBasePrice("005930", LocalDate.of(2026, 12, 24))).willReturn(Optional.empty());
        given(chartRepository.findDaily("005930")).willReturn(List.of());

        assertThat(sut.resolve("005930")).isEmpty();
    }
}
