package arile.toy.stocksystem.stockserver.market.holiday.service;

import arile.toy.stocksystem.stockserver.exception.market.PastMarketHolidayDateException;
import arile.toy.stocksystem.stockserver.market.holiday.entity.MarketHolidayEntity;
import arile.toy.stocksystem.stockserver.market.holiday.repository.MarketHolidayRedisPublisher;
import arile.toy.stocksystem.stockserver.market.holiday.repository.MarketHolidayRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

@Service
@RequiredArgsConstructor
public class MarketHolidayService {

    // 휴장일 판정(MarketTimeChecker)과 같은 기준으로 "오늘"을 계산 (서버 기본 시간대가 UTC여도 KST 기준 유지)
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final MarketHolidayRepository marketHolidayRepository;
    private final MarketHolidayRedisPublisher marketHolidayRedisPublisher;

    public List<MarketHolidayEntity> getAll() {
        return marketHolidayRepository.findAllByOrderByHolidayDateAsc();
    }

    @Transactional
    public MarketHolidayEntity addHoliday(LocalDate date, String memo) {
        if (!date.isAfter(LocalDate.now(KST))) {
            throw new PastMarketHolidayDateException();
        }

        MarketHolidayEntity entity = marketHolidayRepository.findById(date)
                .orElseGet(() -> marketHolidayRepository.save(MarketHolidayEntity.of(date, memo)));

        afterCommit(() -> marketHolidayRedisPublisher.add(date));   // DB 커밋 뒤 반영 (롤백되면 반영 안 함)
        return entity;
    }

    @Transactional
    public void removeHoliday(LocalDate date) {
        marketHolidayRepository.deleteById(date);
        afterCommit(() -> marketHolidayRedisPublisher.remove(date));
    }

    /** 트랜잭션 안이면 커밋 뒤, 아니면 바로 (실패는 MarketHolidaySyncJob 이 다시 맞춤) */
    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            action.run();
                        }
                    });
        } else {
            action.run();
        }
    }
}
