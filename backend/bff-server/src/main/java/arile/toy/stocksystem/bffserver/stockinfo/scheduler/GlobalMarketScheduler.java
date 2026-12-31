package arile.toy.stocksystem.bffserver.stockinfo.scheduler;

import arile.toy.stocksystem.bffserver.stockinfo.client.NaverStockCrawlerClient;
import arile.toy.stocksystem.bffserver.stockinfo.dto.GlobalMarketResponse;
import arile.toy.stocksystem.bffserver.stockinfo.event.GlobalMarketRedisPublisher;
import arile.toy.stocksystem.bffserver.stockinfo.repository.GlobalMarketSnapshotRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

@Component
@RequiredArgsConstructor
@Slf4j
public class GlobalMarketScheduler {

    private static final String LOCK_KEY = "market:global:lock";

    private final NaverStockCrawlerClient naverStockCrawlerClient;
    private final StringRedisTemplate redisTemplate;
    // 락 유지 시간 = 실제 주기: 평일 8초(10초마다), 주말 1시간
    private final CrawlSchedulePolicy crawlSchedulePolicy;
    private final Clock clock;
    private final GlobalMarketSnapshotRepository snapshotRepository;
    private final GlobalMarketRedisPublisher publisher;

    @Scheduled(fixedRate = 10_000)
    public void broadcastGlobalMarket() {
        if (!tryAcquireLock()) {
            return; // 다른 인스턴스가 이번 주기 담당
        }

        try {
            GlobalMarketResponse response = new GlobalMarketResponse(
                    naverStockCrawlerClient.getExchangeRates()
            );
            snapshotRepository.save(response);
            publisher.publish(response);
        } catch (Exception e) {
            log.error("환율/세계지수 브로드캐스트 실패", e);
        }
    }

    private boolean tryAcquireLock() {
        Boolean acquired = redisTemplate.opsForValue()
                .setIfAbsent(LOCK_KEY, "1", crawlSchedulePolicy.globalLockTtl(clock.instant()));
        return Boolean.TRUE.equals(acquired);
    }
}
