package arile.toy.stocksystem.bffserver.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

@Configuration
public class RestClientConfig {

    // 내부 서버(stock·account) 호출 타임아웃 (상대 서버가 멈춰도 요청 스레드가 무기한 기다리지 않게)
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    static final Duration READ_TIMEOUT = Duration.ofSeconds(3);

    @Bean
    public RestClient restClient() {
        // 타임아웃이 있는 요청 팩토리 사용 (메시지 변환기는 RestClient 기본값)
        return RestClient.builder()
                .requestFactory(requestFactory(CONNECT_TIMEOUT, READ_TIMEOUT))
                .build();
    }

    /** 연결·읽기 타임아웃이 있는 요청 팩토리 (SlackNotifier 도 사용) */
    public static SimpleClientHttpRequestFactory requestFactory(Duration connectTimeout, Duration readTimeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);
        return requestFactory;
    }
}
