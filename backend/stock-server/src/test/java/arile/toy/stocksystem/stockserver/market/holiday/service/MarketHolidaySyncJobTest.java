package arile.toy.stocksystem.stockserver.market.holiday.service;

import arile.toy.stocksystem.stockserver.market.holiday.entity.MarketHolidayEntity;
import arile.toy.stocksystem.stockserver.market.holiday.repository.MarketHolidayRedisPublisher;
import arile.toy.stocksystem.stockserver.market.holiday.repository.MarketHolidayRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.QueryTimeoutException;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;

@DisplayName("[Job] 휴장일 DB → Redis 전체 동기화 테스트")
@ExtendWith(MockitoExtension.class)
class MarketHolidaySyncJobTest {

    @InjectMocks private MarketHolidaySyncJob sut;
    @Mock private MarketHolidayRepository repository;
    @Mock private MarketHolidayRedisPublisher publisher;

    @Test
    @DisplayName("DB 의 휴장일 전체로 Redis 를 바꾼다 (기동 때도 같음)")
    void sync() {
        given(repository.findAll()).willReturn(List.of(
                MarketHolidayEntity.of(LocalDate.of(2026, 12, 31), "연말"),
                MarketHolidayEntity.of(LocalDate.of(2027, 1, 1), "신정")));

        sut.onReady();

        then(publisher).should().replaceAll(List.of(LocalDate.of(2026, 12, 31), LocalDate.of(2027, 1, 1)));
    }

    @Test
    @DisplayName("Redis 오류여도 예외 없이 다음 주기에 다시 시도한다")
    void redisFailure() {
        given(repository.findAll()).willReturn(List.of());
        willThrow(new QueryTimeoutException("down")).given(publisher).replaceAll(any());

        assertThatNoException().isThrownBy(sut::sync);
    }
}
