package arile.toy.stocksystem.stockserver.config;

import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

@Configuration
public class RestClientConfig {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(10);

    /**
     * 정산 호출 전용 읽기 타임아웃
     * account-server 가 체결 스트림 소진을 최대 60초 기다린 뒤 전 계좌를 정산하므로
     * 기본 10초로는 정산이 끝나기 전에 끊김 (정산 자체는 account-server 에서 계속 진행되지만 결과를 모름)
     */
    static final Duration SETTLEMENT_READ_TIMEOUT = Duration.ofMinutes(3);

    @Bean
    @Primary   // RestClient 가 2개가 되어 기본 주입 대상을 지정
    public RestClient restClient(ObjectProvider<ObservationRegistry> observationRegistry) {
        return build(READ_TIMEOUT, observationRegistry);
    }

    /** AccountApiClient 의 settle·settleAll 전용 */
    @Bean
    public RestClient settlementRestClient(ObjectProvider<ObservationRegistry> observationRegistry) {
        return build(SETTLEMENT_READ_TIMEOUT, observationRegistry);
    }

    private static RestClient build(Duration readTimeout, ObjectProvider<ObservationRegistry> observationRegistry) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
        requestFactory.setReadTimeout(readTimeout);

        return RestClient.builder()
                .requestFactory(requestFactory)
                .observationRegistry(observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP))
                .build();
    }
}
