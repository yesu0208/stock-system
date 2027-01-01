package arile.toy.stocksystem.bffserver.config;

import arile.toy.stocksystem.bffserver.external.stock.event.subscriber.RedisStockSummaryEventSubscriber;
import arile.toy.stocksystem.bffserver.market.phase.RedisGlobalMarketPhaseEventSubscriber;
import arile.toy.stocksystem.bffserver.market.phase.RedisInterestAppliedEventSubscriber;
import arile.toy.stocksystem.bffserver.market.phase.RedisMarketCloseEventSubscriber;
import arile.toy.stocksystem.bffserver.market.phase.RedisMarketPhaseEventSubscriber;
import arile.toy.stocksystem.bffserver.market.phase.RedisRankUpdatedEventSubscriber;
import arile.toy.stocksystem.bffserver.stomp.session.WebSocketSessionRevocationBroadcaster;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.config.RedisListenerConfigUtils;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.listener.Topic;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collection;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class RedisSubscriberConfigTest {

    private final RedisConnectionFactory connectionFactory = mock(RedisConnectionFactory.class);
    private final RedisStockSummaryEventSubscriber stockSummary = mock(RedisStockSummaryEventSubscriber.class);
    private final RedisMarketCloseEventSubscriber marketClose = mock(RedisMarketCloseEventSubscriber.class);
    private final RedisMarketPhaseEventSubscriber marketPhase = mock(RedisMarketPhaseEventSubscriber.class);
    private final RedisGlobalMarketPhaseEventSubscriber globalPhase = mock(RedisGlobalMarketPhaseEventSubscriber.class);
    private final RedisInterestAppliedEventSubscriber interestApplied = mock(RedisInterestAppliedEventSubscriber.class);
    private final RedisRankUpdatedEventSubscriber rankUpdated = mock(RedisRankUpdatedEventSubscriber.class);
    private final WebSocketSessionRevocationBroadcaster sessionRevocation = mock(WebSocketSessionRevocationBroadcaster.class);

    private final RedisSubscriberConfig config = new RedisSubscriberConfig(
            connectionFactory, stockSummary, marketClose, marketPhase, globalPhase, interestApplied, rankUpdated,
            sessionRevocation);

    @Test
    @DisplayName("Spring Boot 자동 구성과 함께 떠도 리스너 컨테이너는 이 설정의 것 하나만 있다")
    void onlyOneListenerContainerWithAutoConfiguration() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataRedisAutoConfiguration.class))
                .withUserConfiguration(RedisSubscriberConfig.class)
                .withBean(RedisConnectionFactory.class, () -> connectionFactory)
                .withBean(RedisStockSummaryEventSubscriber.class, () -> stockSummary)
                .withBean(RedisMarketCloseEventSubscriber.class, () -> marketClose)
                .withBean(RedisMarketPhaseEventSubscriber.class, () -> marketPhase)
                .withBean(RedisGlobalMarketPhaseEventSubscriber.class, () -> globalPhase)
                .withBean(RedisInterestAppliedEventSubscriber.class, () -> interestApplied)
                .withBean(RedisRankUpdatedEventSubscriber.class, () -> rankUpdated)
                .withBean(WebSocketSessionRevocationBroadcaster.class, () -> sessionRevocation)
                // 실제 Redis 가 없으므로 컨테이너가 구독을 시작하지 않게 함
                .withBean("disableListenerContainerStartup", BeanPostProcessor.class, () -> new BeanPostProcessor() {
                    @Override
                    public Object postProcessBeforeInitialization(Object bean, String beanName) {
                        if (bean instanceof RedisMessageListenerContainer container) {
                            container.setAutoStartup(false);
                        }
                        return bean;
                    }
                })
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBeanNamesForType(RedisMessageListenerContainer.class))
                            .containsExactly(RedisListenerConfigUtils.REDIS_MESSAGE_LISTENER_BEAN_NAME);
                });
    }

    @Test
    @DisplayName("각 구독자를 약속된 채널에 등록한 리스너 컨테이너를 생성한다")
    @SuppressWarnings("unchecked")
    void redisContainer() {
        RedisMessageListenerContainer container = config.redisContainer();

        assertThat(container.getConnectionFactory()).isSameAs(connectionFactory);

        Map<MessageListener, Collection<Topic>> listenerTopics =
                (Map<MessageListener, Collection<Topic>>) ReflectionTestUtils.getField(container, "listenerTopics");

        assertThat(listenerTopics).hasSize(7);
        assertThat(listenerTopics.get(stockSummary)).containsExactly(new ChannelTopic("summary:event"));
        assertThat(listenerTopics.get(marketClose)).containsExactly(new ChannelTopic("market:close"));
        assertThat(listenerTopics.get(marketPhase)).containsExactly(new ChannelTopic("market-phase"));
        assertThat(listenerTopics.get(globalPhase)).containsExactly(new ChannelTopic("market:global-phase"));
        assertThat(listenerTopics.get(interestApplied)).containsExactly(new ChannelTopic("account:interest-applied"));
        assertThat(listenerTopics.get(rankUpdated)).containsExactly(new ChannelTopic("account:rank-updated"));
        assertThat(listenerTopics.get(sessionRevocation))
                .containsExactly(new ChannelTopic(WebSocketSessionRevocationBroadcaster.CHANNEL));
    }
}
