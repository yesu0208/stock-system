package arile.toy.stocksystem.bffserver.account.event.subscriber;

import arile.toy.stocksystem.bffserver.account.service.ValuationPushScheduler;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.connection.Message;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class RedisAccountUpdateEventSubscriberTest {

    private final ValuationPushScheduler valuationPushScheduler = mock(ValuationPushScheduler.class);
    private final RedisAccountUpdateEventSubscriber subscriber =
            new RedisAccountUpdateEventSubscriber(new ObjectMapper(), valuationPushScheduler);

    private static Message message(String json) {
        return new DefaultMessage("account:update:user1".getBytes(StandardCharsets.UTF_8),
                json.getBytes(StandardCharsets.UTF_8));
    }

    // 잔고가 바뀐 이벤트는 기다리지 않고 바로, 계좌를 한 번만 읽어 계좌·포트폴리오를 함께 보냄
    @Test
    @DisplayName("계좌 변경 이벤트의 사용자에게 바로 계좌·포트폴리오를 보낸다")
    void onMessage() {
        subscriber.onMessage(message("{\"username\": \"user1\"}"), null);

        verify(valuationPushScheduler).pushNow("user1");
    }

    @Test
    @DisplayName("JSON이 깨져 있으면 예외 없이 무시한다")
    void brokenJson_ignored() {
        assertThatCode(() -> subscriber.onMessage(message("not json"), null)).doesNotThrowAnyException();

        verifyNoInteractions(valuationPushScheduler);
    }
}
