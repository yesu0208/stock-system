package arile.toy.stocksystem.stockserver.common.cleanup;

import arile.toy.stocksystem.stockserver.trade.outbox.entity.OutboxStatus;
import arile.toy.stocksystem.stockserver.trade.outbox.repository.TradeOutboxRepository;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandOutboxRepository;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * outbox 적체 지표 (30초마다 개수 조회 → 게이지)
 *  outbox.pending{type=trade}            발행 대기 체결 이벤트
 *  outbox.pending{type=account_command}  전송 대기 계좌 명령
 *  outbox.failed{type=account_command}   재시도 한도를 넘긴 계좌 명령 (수동 확인 필요)
 * 알림 규칙: deploy/monitoring/prometheus/rules/stock-system.yml
 * 값을 담은 객체를 게이지가 직접 붙잡아 둠(strongReference) → 테스트·재기동 중에 GC 로 NaN 이 되지 않게
 */
@Slf4j
@Component
public class OutboxBacklogGauge {

    private final TradeOutboxRepository tradeOutboxRepository;
    private final AccountCommandOutboxRepository accountCommandOutboxRepository;
    private final AtomicLong tradePending = new AtomicLong();
    private final AtomicLong commandPending = new AtomicLong();
    private final AtomicLong commandFailed = new AtomicLong();

    public OutboxBacklogGauge(TradeOutboxRepository tradeOutboxRepository,
                              AccountCommandOutboxRepository accountCommandOutboxRepository,
                              ObjectProvider<MeterRegistry> meterRegistry) {
        this.tradeOutboxRepository = tradeOutboxRepository;
        this.accountCommandOutboxRepository = accountCommandOutboxRepository;
        MeterRegistry registry = meterRegistry.getIfAvailable(() -> Metrics.globalRegistry);
        Gauge.builder("outbox.pending", tradePending, AtomicLong::get).tag("type", "trade").strongReference(true).register(registry);
        Gauge.builder("outbox.pending", commandPending, AtomicLong::get).tag("type", "account_command").strongReference(true).register(registry);
        Gauge.builder("outbox.failed", commandFailed, AtomicLong::get).tag("type", "account_command").strongReference(true).register(registry);
    }

    @Scheduled(initialDelay = 30_000L, fixedDelay = 30_000L)
    public void refresh() {
        try {
            tradePending.set(tradeOutboxRepository.countByStatus(OutboxStatus.PENDING));
            commandPending.set(accountCommandOutboxRepository.countByStatus(AccountCommandStatus.PENDING));
            commandFailed.set(accountCommandOutboxRepository.countByStatus(AccountCommandStatus.FAILED));
        } catch (RuntimeException e) {
            log.warn("Outbox backlog gauge refresh failed.", e);
        }
    }
}
