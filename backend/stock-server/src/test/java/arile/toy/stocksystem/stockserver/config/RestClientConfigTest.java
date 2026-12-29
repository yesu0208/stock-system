package arile.toy.stocksystem.stockserver.config;

import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("[Config] RestClient 설정 테스트")
class RestClientConfigTest {

    @Test
    @DisplayName("타임아웃이 설정된 RestClient를 생성한다")
    void restClient() {
        var observationRegistry = new DefaultListableBeanFactory().getBeanProvider(ObservationRegistry.class);

        assertThat(new RestClientConfig().restClient(observationRegistry)).isNotNull();
    }

    @Test
    @DisplayName("정산 전용 RestClient 는 읽기 타임아웃이 3분이다 (account 가 스트림 소진을 최대 60초 기다림)")
    void settlementRestClient() {
        var observationRegistry = new DefaultListableBeanFactory().getBeanProvider(ObservationRegistry.class);

        assertThat(new RestClientConfig().settlementRestClient(observationRegistry)).isNotNull();
        assertThat(RestClientConfig.SETTLEMENT_READ_TIMEOUT).isEqualTo(Duration.ofMinutes(3));
    }
}
