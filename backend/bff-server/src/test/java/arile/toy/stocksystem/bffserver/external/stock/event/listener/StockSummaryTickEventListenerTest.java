package arile.toy.stocksystem.bffserver.external.stock.event.listener;

import arile.toy.stocksystem.bffserver.account.service.ValuationPushScheduler;
import arile.toy.stocksystem.bffserver.external.stock.event.StockSummaryTickEvent;
import arile.toy.stocksystem.bffserver.session.UserRedisSubscriptionRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class StockSummaryTickEventListenerTest {

    private static final StockSummaryTickEvent EVENT = new StockSummaryTickEvent("005930");

    @Mock private ValuationPushScheduler valuationPushScheduler;
    @Mock private UserRedisSubscriptionRegistry subscriptionManager;

    @InjectMocks
    private StockSummaryTickEventListener listener;

    // 틱마다 바로 계산해 보내지 않고, 그 종목 보유 접속자를 표시만 함 (주기마다 묶어 보냄)
    @Test
    @DisplayName("틱이 오면 종목코드와 접속자 목록을 넘겨 다시 보낼 대상을 표시한다")
    void marksHoldersOnTick() {
        Set<String> users = Set.of("user1", "user2");
        given(subscriptionManager.getAllConnectedUsernames()).willReturn(users);

        listener.handleAccountUpdate(EVENT);

        verify(valuationPushScheduler).onTick("005930", users);
    }

    @Test
    @DisplayName("접속자 목록 조회가 실패해도 예외를 던지지 않는다 (다른 이벤트 리스너에 영향 없음)")
    void registryFails_swallowed() {
        given(subscriptionManager.getAllConnectedUsernames()).willThrow(new IllegalStateException("boom"));

        assertThatCode(() -> listener.handleAccountUpdate(EVENT)).doesNotThrowAnyException();

        verifyNoInteractions(valuationPushScheduler);
    }
}
