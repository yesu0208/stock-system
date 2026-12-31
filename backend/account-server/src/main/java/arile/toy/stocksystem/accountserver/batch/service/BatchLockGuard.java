package arile.toy.stocksystem.accountserver.batch.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 레버리지 이자·등급 배치와 겹치면 안 되는 관리 작업(계좌 초기화·기업 행위)을 배치 락을 잡고 실행
 * 배치는 락을 못 잡으면 그 회차를 건너뛰고 5분 뒤 다시 시도함
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BatchLockGuard {

    public static final List<String> BATCH_LOCK_KEYS = List.of("lock:leverage:daily-batch", "lock:rank:daily-batch");
    static final Duration LOCK_TTL = Duration.ofMinutes(2);

    private final StringRedisTemplate redisTemplate;

    /** 락을 모두 잡으면 실행해 결과를, 하나라도 못 잡으면(배치 실행 중) empty */
    public <T> Optional<T> runExclusive(String owner, Supplier<T> work) {
        List<String> acquired = new ArrayList<>();
        try {
            for (String key : BATCH_LOCK_KEYS) {
                if (!Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent(key, owner, LOCK_TTL))) {
                    log.info("{} refused: batch running. lock={}", owner, key);
                    return Optional.empty();
                }
                acquired.add(key);
            }
            return Optional.ofNullable(work.get());
        } finally {
            acquired.forEach(redisTemplate::delete);
        }
    }
}
