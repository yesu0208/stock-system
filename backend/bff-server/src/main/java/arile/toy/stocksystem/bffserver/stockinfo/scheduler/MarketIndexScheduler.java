package arile.toy.stocksystem.bffserver.stockinfo.scheduler;

import arile.toy.stocksystem.bffserver.stockinfo.client.NaverStockCrawlerClient;
import arile.toy.stocksystem.bffserver.stockinfo.dto.MarketMainResponse;
import arile.toy.stocksystem.bffserver.stockinfo.event.MarketMainRedisPublisher;
import arile.toy.stocksystem.bffserver.stockinfo.repository.MarketMainSnapshotRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

@Component
@RequiredArgsConstructor
@Slf4j
public class MarketIndexScheduler {

    private static final String LOCK_KEY = "market:main:lock";

    private final NaverStockCrawlerClient naverStockCrawlerClient;
    private final StringRedisTemplate redisTemplate;
    // 락 유지 시간 = 실제 주기: 장 시간 8초(10초마다), 그 밖 5분
    private final CrawlSchedulePolicy crawlSchedulePolicy;
    private final Clock clock;
    private final MarketMainSnapshotRepository snapshotRepository;
    private final MarketMainRedisPublisher publisher;

    @Scheduled(fixedRate = 10_000)
    public void broadcastMarketIndices() {
        if (!tryAcquireLock()) {
            return; // 다른 인스턴스가 이번 주기 담당
        }

        try {
            MarketMainResponse response = naverStockCrawlerClient.getMarketIndices();
            snapshotRepository.save(response);
            publisher.publish(response);
        } catch (Exception e) {
            log.error("지수 브로드캐스트 실패", e);
        }
    }

    private boolean tryAcquireLock() {
        Boolean acquired = redisTemplate.opsForValue()
                .setIfAbsent(LOCK_KEY, "1", crawlSchedulePolicy.indexLockTtl(clock.instant()));
        return Boolean.TRUE.equals(acquired);
    }
}
