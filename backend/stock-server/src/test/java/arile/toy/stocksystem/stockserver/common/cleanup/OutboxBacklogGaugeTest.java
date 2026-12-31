package arile.toy.stocksystem.stockserver.common.cleanup;

import arile.toy.stocksystem.stockserver.trade.outbox.entity.OutboxStatus;
import arile.toy.stocksystem.stockserver.trade.outbox.repository.TradeOutboxRepository;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandOutboxRepository;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandStatus;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

@DisplayName("[Metric] outbox 적체 게이지 테스트")
class OutboxBacklogGaugeTest {

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("대기·실패 개수를 type 태그별 게이지로 보여 준다")
    void refresh() {
        TradeOutboxRepository trades = mock(TradeOutboxRepository.class);
        AccountCommandOutboxRepository commands = mock(AccountCommandOutboxRepository.class);
        given(trades.countByStatus(OutboxStatus.PENDING)).willReturn(12L);
        given(commands.countByStatus(AccountCommandStatus.PENDING)).willReturn(3L);
        given(commands.countByStatus(AccountCommandStatus.FAILED)).willReturn(1L);
        MeterRegistry registry = new SimpleMeterRegistry();
        ObjectProvider<MeterRegistry> provider = mock(ObjectProvider.class);
        given(provider.getIfAvailable(any(Supplier.class))).willReturn(registry);

        new OutboxBacklogGauge(trades, commands, provider).refresh();

        assertThat(registry.get("outbox.pending").tag("type", "trade").gauge().value()).isEqualTo(12.0);
        assertThat(registry.get("outbox.pending").tag("type", "account_command").gauge().value()).isEqualTo(3.0);
        assertThat(registry.get("outbox.failed").tag("type", "account_command").gauge().value()).isEqualTo(1.0);
    }
}
