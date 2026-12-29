package arile.toy.stocksystem.common.redis;

import org.apache.commons.pool2.impl.GenericObjectPoolConfig;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettucePoolingClientConfiguration;

import java.time.Duration;

/**
 * Lettuce 연결 풀 설정 (세 서버 공용)
 *
 * 일반 명령은 공유 연결 하나(shareNativeConnection)로 충분하지만, 컨슈머의 XREADGROUP ... BLOCK 같은 블로킹 명령은
 * 전용 연결이 필요하다. 풀이 없으면 호출마다 연결을 새로 열고 닫으므로(컨슈머 10개 × 초당 10회 = 초당 약 100번 TCP 연결)
 * 블로킹·트랜잭션 명령은 풀에서 빌려 쓴다.
 */
public final class PooledRedisConnectionFactory {

    private PooledRedisConnectionFactory() {
    }

    /**
     * @param maxTotal 풀 최대 연결 수 (블로킹 컨슈머 수 + 여유)
     */
    public static LettuceConnectionFactory create(String host, int port, int maxTotal) {
        var standalone = new RedisStandaloneConfiguration();
        standalone.setHostName(host);
        standalone.setPort(port);

        GenericObjectPoolConfig<io.lettuce.core.api.StatefulConnection<?, ?>> pool = new GenericObjectPoolConfig<>();
        pool.setMaxTotal(maxTotal);
        pool.setMaxIdle(maxTotal);
        pool.setMinIdle(2);
        pool.setMaxWait(Duration.ofSeconds(2));
        pool.setTestWhileIdle(true);
        pool.setTimeBetweenEvictionRuns(Duration.ofSeconds(30));

        LettuceClientConfiguration client = LettucePoolingClientConfiguration.builder()
                .poolConfig(pool)
                .commandTimeout(Duration.ofSeconds(3))   // BLOCK 100ms·Lua 스크립트보다 충분히 김
                .build();

        LettuceConnectionFactory factory = new LettuceConnectionFactory(standalone, client);
        factory.setShareNativeConnection(true);   // 일반 명령은 공유 연결 (기본값이지만 의도를 드러냄)
        return factory;
    }
}
