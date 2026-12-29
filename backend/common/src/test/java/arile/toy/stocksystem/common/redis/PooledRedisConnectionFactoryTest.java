package arile.toy.stocksystem.common.redis;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettucePoolingClientConfiguration;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("[Redis] 연결 풀 설정 테스트")
class PooledRedisConnectionFactoryTest {

    @Test
    @DisplayName("풀 설정(최대 연결 수·대기 시간)을 쓰고, 일반 명령은 공유 연결을 쓴다")
    void createsPoolingFactory() {
        LettuceConnectionFactory factory = PooledRedisConnectionFactory.create("localhost", 6379, 24);

        assertThat(factory.getClientConfiguration()).isInstanceOf(LettucePoolingClientConfiguration.class);
        var pool = ((LettucePoolingClientConfiguration) factory.getClientConfiguration()).getPoolConfig();
        assertThat(pool.getMaxTotal()).isEqualTo(24);
        assertThat(pool.getMaxWaitDuration()).isEqualTo(Duration.ofSeconds(2));
        assertThat(factory.getShareNativeConnection()).isTrue();
        assertThat(factory.getHostName()).isEqualTo("localhost");
        assertThat(factory.getPort()).isEqualTo(6379);
    }
}
