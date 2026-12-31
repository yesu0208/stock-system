package arile.toy.stocksystem.stockserver.market.state;

import arile.toy.stocksystem.stockserver.external.stock.manager.ExternalStockProperties;
import arile.toy.stocksystem.stockserver.market.phase.StockServerMarketPhase;
import arile.toy.stocksystem.stockserver.market.phase.StockServerMarketPhaseRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

@DisplayName("[State] 거래 차단 판단 테스트")
class TradingHaltServiceTest {

    private ValueOperations<String, String> valueOps;
    private StockTradingState state;
    private StockServerMarketPhaseRegistry phaseRegistry;
    private TradingHaltService sut;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        given(redisTemplate.opsForValue()).willReturn(valueOps);
        given(valueOps.multiGet(anyList())).willReturn(Arrays.asList(null, null));
        state = mock(StockTradingState.class);
        phaseRegistry = new StockServerMarketPhaseRegistry();
        phaseRegistry.setPhase("005930", StockServerMarketPhase.OPEN);
        ExternalStockProperties properties = mock(ExternalStockProperties.class);
        given(properties.getOpen()).willReturn(List.of("005930"));
        sut = new TradingHaltService(redisTemplate, state, phaseRegistry, properties, 60,
                new DefaultListableBeanFactory().getBeanProvider(MeterRegistry.class));
    }

    @Test
    @DisplayName("관리자 전체·종목 차단 스위치를 읽는다")
    void manual() {
        given(valueOps.multiGet(List.of("trading:halt:all", "trading:halt:005930"))).willReturn(Arrays.asList("1", null));
        assertThat(sut.haltReason("005930")).contains(TradingHaltService.HaltReason.MANUAL_ALL);

        given(valueOps.multiGet(List.of("trading:halt:all", "trading:halt:005930"))).willReturn(Arrays.asList("0", "true"));
        assertThat(sut.haltReason("005930")).contains(TradingHaltService.HaltReason.MANUAL_STOCK);
    }

    @Test
    @DisplayName("거래소 거래정지 표시면 차단, 아무것도 없으면 통과")
    void exchangeHalt() {
        assertThat(sut.haltReason("005930")).isEmpty();

        given(state.isExchangeHalted("005930")).willReturn(true);
        assertThat(sut.haltReason("005930")).contains(TradingHaltService.HaltReason.EXCHANGE_HALT);
    }

    @Test
    @DisplayName("정규장 중 60초 넘게 체결·호가 틱이 없으면 시세 멈춤으로 차단, 틱이 다시 오면 해제")
    void feedStale() {
        given(state.millisSinceLastTick()).willReturn(61_000L);
        sut.checkFeed();
        assertThat(sut.haltReason("005930")).contains(TradingHaltService.HaltReason.FEED_STALE);

        given(state.millisSinceLastTick()).willReturn(1_000L);
        sut.checkFeed();
        assertThat(sut.haltReason("005930")).isEmpty();
    }

    @Test
    @DisplayName("애프터마켓에서도 60초 넘게 틱이 없으면 시세 멈춤으로 차단한다")
    void feedStale_afterMarket() {
        phaseRegistry.setPhase("005930", StockServerMarketPhase.AFTER);
        given(state.millisSinceLastTick()).willReturn(61_000L);

        sut.checkFeed();

        assertThat(sut.haltReason("005930")).contains(TradingHaltService.HaltReason.FEED_STALE);
    }

    @Test
    @DisplayName("정규장·애프터마켓이 아니면(단일가·장 마감) 틱이 없어도 시세 멈춤으로 보지 않는다")
    void feedStale_onlyDuringOpen() {
        phaseRegistry.setPhase("005930", StockServerMarketPhase.MORNING_CALL);
        given(state.millisSinceLastTick()).willReturn(Long.MAX_VALUE);

        sut.checkFeed();

        assertThat(sut.isFeedStale()).isFalse();
    }

    @Test
    @DisplayName("Redis 를 못 읽으면 차단하지 않는다")
    void redisFailure() {
        given(valueOps.multiGet(anyList())).willThrow(new QueryTimeoutException("down"));

        assertThat(sut.haltReason("005930")).isEmpty();
    }
}
