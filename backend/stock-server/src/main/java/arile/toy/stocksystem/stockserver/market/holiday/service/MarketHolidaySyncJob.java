package arile.toy.stocksystem.stockserver.market.holiday.service;

import arile.toy.stocksystem.stockserver.market.holiday.entity.MarketHolidayEntity;
import arile.toy.stocksystem.stockserver.market.holiday.repository.MarketHolidayRedisPublisher;
import arile.toy.stocksystem.stockserver.market.holiday.repository.MarketHolidayRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;

/**
 * 휴장일 DB → Redis 전체 동기화 (기동 때 + 10분마다)
 * 추가·삭제 때 Redis 반영이 실패했거나 Redis 가 비워져도(재기동·유실) 원본(DB)으로 다시 맞춤
 * A·B 서버가 같은 DB 를 쓰므로 둘 다 돌아도 결과는 같음
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MarketHolidaySyncJob {

    private final MarketHolidayRepository marketHolidayRepository;
    private final MarketHolidayRedisPublisher marketHolidayRedisPublisher;

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        sync();
    }

    @Scheduled(initialDelay = 600_000L, fixedDelay = 600_000L)
    public void sync() {
        try {
            List<LocalDate> dates = marketHolidayRepository.findAll().stream()
                    .map(MarketHolidayEntity::getHolidayDate)
                    .toList();
            marketHolidayRedisPublisher.replaceAll(dates);
            log.info("Market holidays synced to Redis. count={}", dates.size());
        } catch (Exception e) {
            log.warn("Market holiday sync to Redis failed. Will retry in 10 minutes.", e);
        }
    }
}
