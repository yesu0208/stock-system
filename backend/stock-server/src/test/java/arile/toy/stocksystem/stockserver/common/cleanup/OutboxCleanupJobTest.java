package arile.toy.stocksystem.stockserver.common.cleanup;

import arile.toy.stocksystem.stockserver.trade.outbox.entity.OutboxStatus;
import arile.toy.stocksystem.stockserver.trade.outbox.repository.TradeOutboxRepository;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandOutboxRepository;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@DisplayName("[Job] outbox 정리 테스트")
class OutboxCleanupJobTest {

    @Test
    @DisplayName("7일 지난 PUBLISHED 체결 이벤트와 DONE 계좌 명령만 지운다 (FAILED 는 남김)")
    void cleanUp() {
        TradeOutboxRepository trades = mock(TradeOutboxRepository.class);
        AccountCommandOutboxRepository commands = mock(AccountCommandOutboxRepository.class);
        OutboxCleanupJob job = new OutboxCleanupJob(trades, commands, 7);
        job.clock = Clock.fixed(Instant.parse("2026-12-24T18:10:00Z"), ZoneOffset.UTC);

        job.cleanUp();

        Instant before = Instant.parse("2026-12-17T18:10:00Z");
        verify(trades).deletePublishedBefore(OutboxStatus.PUBLISHED, before);
        verify(commands).deleteByStatusBefore(AccountCommandStatus.DONE, before);
    }
}
