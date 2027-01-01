package arile.toy.stocksystem.bffserver.config;

import arile.toy.stocksystem.bffserver.external.stock.event.subscriber.RedisStockSummaryEventSubscriber;
import arile.toy.stocksystem.bffserver.market.phase.*;
import arile.toy.stocksystem.bffserver.stomp.session.WebSocketSessionRevocationBroadcaster;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.config.RedisListenerConfigUtils;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import jakarta.annotation.PreDestroy;

@Configuration
@RequiredArgsConstructor
public class RedisSubscriberConfig {

    private final RedisConnectionFactory redisConnectionFactory;
    private final RedisStockSummaryEventSubscriber redisStockSummaryEventSubscriber;
    private final RedisMarketCloseEventSubscriber redisMarketCloseEventSubscriber;
    private final RedisMarketPhaseEventSubscriber redisMarketPhaseEventSubscriber;
    private final RedisGlobalMarketPhaseEventSubscriber redisGlobalMarketPhaseEventSubscriber;
    private final RedisInterestAppliedEventSubscriber redisInterestAppliedEventSubscriber;
    private final RedisRankUpdatedEventSubscriber redisRankUpdatedEventSubscriber;
    private final WebSocketSessionRevocationBroadcaster webSocketSessionRevocationBroadcaster;

    /**
     * 빈 이름을 Spring Data Redis 의 기본 리스너 컨테이너 이름(redisMessageListenerContainer)으로 둔다.
     * Spring Boot 는 이 이름의 빈이 없으면 리스너 컨테이너를 하나 더 만들고, 그러면 컨테이너를 주입받는 곳이
     * 둘 중 하나를 고르지 못해 서버가 뜨지 않는다.
     */
    @Bean(name = RedisListenerConfigUtils.REDIS_MESSAGE_LISTENER_BEAN_NAME)
    public RedisMessageListenerContainer redisContainer() {

        RedisMessageListenerContainer container =
                new RedisMessageListenerContainer();

        container.setConnectionFactory(redisConnectionFactory);
        // 메시지 처리 실행기를 고정 크기로 (지정하지 않으면 메시지마다 새 스레드를 만듦)
        container.setTaskExecutor(redisListenerExecutor);

        container.addMessageListener(
                redisStockSummaryEventSubscriber,
                new ChannelTopic("summary:event")
        );

        container.addMessageListener(
                redisMarketCloseEventSubscriber,
                new ChannelTopic("market:close")
        );

        container.addMessageListener(
                redisMarketPhaseEventSubscriber,
                new ChannelTopic("market-phase")
        );

        container.addMessageListener(
                redisGlobalMarketPhaseEventSubscriber,
                new ChannelTopic("market:global-phase")
        );

        container.addMessageListener(
                redisInterestAppliedEventSubscriber,
                new ChannelTopic("account:interest-applied")
        );

        container.addMessageListener(
                redisRankUpdatedEventSubscriber,
                new ChannelTopic("account:rank-updated")
        );

        // 토큰 폐기 시 모든 인스턴스의 WebSocket 연결 끊기
        container.addMessageListener(
                webSocketSessionRevocationBroadcaster,
                new ChannelTopic(WebSocketSessionRevocationBroadcaster.CHANNEL)
        );

        return container;
    }

    /**
     * Redis Pub/Sub 메시지 처리 스레드풀.
     * 큐가 가득 차면 구독 스레드가 직접 처리(CallerRunsPolicy) → 메시지를 버리지 않고 자연스럽게 속도를 늦춤.
     * 빈(@Bean)으로 등록하지 않음: Executor 빈이 생기면 Spring Boot 기본 applicationTaskExecutor 자동 구성이 꺼질 수 있음
     */
    private final ThreadPoolTaskExecutor redisListenerExecutor = createListenerExecutor();

    private static ThreadPoolTaskExecutor createListenerExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(8);
        executor.setQueueCapacity(10_000);
        executor.setThreadNamePrefix("redis-listener-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(5);
        executor.initialize();
        return executor;
    }

    @PreDestroy
    public void shutdownListenerExecutor() {
        redisListenerExecutor.shutdown();
    }
}
