package arile.toy.stocksystem.bffserver.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class RestClientConfigTest {

    @Test
    @DisplayName("기본 설정의 RestClient를 생성한다")
    void restClient() {
        assertThat(new RestClientConfig().restClient()).isNotNull();
    }

    @Test
    @DisplayName("내부 호출 타임아웃은 연결 2초·읽기 3초다")
    void timeouts() {
        var factory = RestClientConfig.requestFactory(RestClientConfig.CONNECT_TIMEOUT, RestClientConfig.READ_TIMEOUT);

        assertThat(RestClientConfig.CONNECT_TIMEOUT).isEqualTo(Duration.ofSeconds(2));
        assertThat(RestClientConfig.READ_TIMEOUT).isEqualTo(Duration.ofSeconds(3));
        assertThat(ReflectionTestUtils.getField(factory, "connectTimeout")).isEqualTo(2000);
        assertThat(ReflectionTestUtils.getField(factory, "readTimeout")).isEqualTo(3000);
    }
}
