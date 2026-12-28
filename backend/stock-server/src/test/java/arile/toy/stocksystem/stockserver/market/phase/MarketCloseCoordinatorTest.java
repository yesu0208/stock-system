package arile.toy.stocksystem.stockserver.market.phase;

import arile.toy.stocksystem.stockserver.sharding.StockGroupProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.*;

/**
 * 완료 집계 '그룹 이름 집합(SADD/SCARD)' + '정산 담당 1회 선점(SETNX)' 테스트.
 * 단순 INCR 카운트로 세면 같은 그룹이 재시작·중복 실행될 때 두 번 세어, 다른 그룹을 기다리지 않고 정산이 시작된다.
 */
@DisplayName("[Coordinator] 장 마감 그룹 완료 집계 테스트")
@ExtendWith(MockitoExtension.class)
class MarketCloseCoordinatorTest {

    @Mock private StringRedisTemplate redisTemplate;
    @Mock private SetOperations<String, String> setOps;
    @Mock private ValueOperations<String, String> valueOps;
    @Mock private StockGroupProperties stockGroupProperties;

    private final String regularKey = "market:close:done-groups:" + LocalDate.now();
    private final String regularTrigger = "market:close:settle-trigger:" + LocalDate.now();
    private final String afterKey = "after-market:close:done-groups:" + LocalDate.now();
    private final String afterTrigger = "after-market:close:settle-trigger:" + LocalDate.now();

    @BeforeEach
    void setUp() {
        given(redisTemplate.opsForSet()).willReturn(setOps);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        // 거래 그룹 A, B + 마감 전용 그룹 CLOSE -> 거래 그룹 수 2
        lenient().when(stockGroupProperties.getGroups()).thenReturn(Map.of(
                "A", List.of("005930"), "B", List.of("000660"), "CLOSE", List.of()));
    }

    private MarketCloseCoordinator regular(String group) {
        MarketCloseCoordinator coordinator = new MarketCloseCoordinator(redisTemplate, stockGroupProperties);
        ReflectionTestUtils.setField(coordinator, "serverGroup", group);
        return coordinator;
    }

    private AfterMarketCloseCoordinator after(String group) {
        AfterMarketCloseCoordinator coordinator = new AfterMarketCloseCoordinator(redisTemplate, stockGroupProperties);
        ReflectionTestUtils.setField(coordinator, "serverGroup", group);
        return coordinator;
    }

    @DisplayName("완료 그룹 수가 거래 그룹 수(CLOSE 제외)에 못 미치면 마지막이 아니다")
    @Test
    void givenNotAllDone_whenMarking_thenNotLast() {
        given(setOps.size(regularKey)).willReturn(1L);

        boolean last = regular("A").markDoneAndCheckLast();

        assertThat(last).isFalse();
        then(setOps).should().add(regularKey, "A");
        then(redisTemplate).should().expire(regularKey, Duration.ofHours(2));
        then(valueOps).shouldHaveNoInteractions();
    }

    @DisplayName("모든 거래 그룹이 끝났고 정산 담당 선점에 성공하면 마지막 그룹이다")
    @Test
    void givenAllDone_whenMarking_thenLast() {
        given(setOps.size(regularKey)).willReturn(2L);
        given(valueOps.setIfAbsent(regularTrigger, "B", Duration.ofHours(2))).willReturn(true);

        assertThat(regular("B").markDoneAndCheckLast()).isTrue();
    }

    @DisplayName("같은 그룹이 두 번 완료 표시해도 집합이라 한 번만 센다 (다른 그룹을 기다림)")
    @Test
    void givenSameGroupTwice_whenMarking_thenStillWaits() {
        // 집합이므로 A 를 두 번 넣어도 크기는 1
        given(setOps.size(regularKey)).willReturn(1L);

        assertThat(regular("A").markDoneAndCheckLast()).isFalse();
        assertThat(regular("A").markDoneAndCheckLast()).isFalse();
        then(valueOps).shouldHaveNoInteractions();
    }

    @DisplayName("두 그룹이 거의 동시에 끝나도 정산 담당은 한 서버만 된다")
    @Test
    void givenRaceOnLast_whenMarking_thenOnlyOneWins() {
        given(setOps.size(regularKey)).willReturn(2L);
        given(valueOps.setIfAbsent(eq(regularTrigger), anyString(), eq(Duration.ofHours(2)))).willReturn(true, false);

        assertThat(regular("A").markDoneAndCheckLast()).isTrue();
        assertThat(regular("B").markDoneAndCheckLast()).isFalse();
    }

    @DisplayName("집합 크기 조회 결과가 null이면 마지막이 아니다")
    @Test
    void givenNullCount_whenMarking_thenNotLast() {
        given(setOps.size(regularKey)).willReturn(null);

        assertThat(regular("A").markDoneAndCheckLast()).isFalse();
    }

    @DisplayName("애프터마켓 코디네이터는 별도 키로 집계한다")
    @Test
    void givenAfterMarket_whenMarking_thenUsesSeparateKey() {
        given(setOps.size(afterKey)).willReturn(2L);
        given(valueOps.setIfAbsent(afterTrigger, "A", Duration.ofHours(2))).willReturn(true);

        assertThat(after("A").markDoneAndCheckLast()).isTrue();
        then(setOps).should().add(afterKey, "A");
        then(redisTemplate).should().expire(afterKey, Duration.ofHours(2));
    }

    @DisplayName("애프터마켓: 완료 그룹 수가 거래 그룹 수에 못 미치면 마지막이 아니다")
    @Test
    void givenAfterMarketNotAllDone_whenMarking_thenNotLast() {
        given(setOps.size(afterKey)).willReturn(1L);

        assertThat(after("A").markDoneAndCheckLast()).isFalse();
    }
}
