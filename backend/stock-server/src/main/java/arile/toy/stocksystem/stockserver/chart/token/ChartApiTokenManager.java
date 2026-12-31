package arile.toy.stocksystem.stockserver.chart.token;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.UUID;

/**
 * KIS 차트(REST) API 접근 토큰
 * 1분마다 확인해 토큰이 없거나 만료 1시간 전이면 갱신
 *  - 먼저 Redis 의 공유 토큰을 읽음 (다른 서버가 발급한 것) → 재기동·배포 때 다시 발급하지 않음
 *  - 발급은 Redis 락을 잡은 서버 하나만 → 받은 토큰을 만료 시각까지 Redis 에 공유
 *    (A·B 서버가 같은 앱키로 따로 발급하면 앞서 받은 토큰이 무효가 될 수 있음)
 *  - 실패하면 1→2→4…분 뒤 재시도 (최대 30분, KIS 토큰 발급은 1분당 1회)
 * Redis 를 못 쓰면 이 서버가 직접 발급
 */
@Component
@Slf4j
public class ChartApiTokenManager {

    static final String REDIS_TOKEN_KEY = "kis:chart-api:token";
    static final String REDIS_LOCK_KEY = "kis:chart-api:token:lock";
    static final Duration REFRESH_BEFORE = Duration.ofHours(1);
    static final Duration DEFAULT_VALIDITY = Duration.ofHours(23);   // 응답에 만료 정보가 없을 때 (KIS 유효기간 24시간)
    static final Duration MIN_BACKOFF = Duration.ofMinutes(1);
    static final Duration MAX_BACKOFF = Duration.ofMinutes(30);
    static final Duration LOCK_TTL = Duration.ofSeconds(70);
    private static final DateTimeFormatter EXPIRED_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final WebClient chartApiWebClient;

    @Value("${chart-api.appkey}")
    private String appKey;

    @Value("${chart-api.appsecret}")
    private String appSecret;

    private volatile String accessToken;
    private volatile Instant expiresAt;
    private Instant nextAttemptAt = Instant.EPOCH;
    private int consecutiveFailures;

    private StringRedisTemplate redisTemplate;   // 서버 간 토큰 공유 (테스트에서는 없음)

    Clock clock = Clock.systemUTC();

    public ChartApiTokenManager(WebClient chartApiWebClient) {
        this.chartApiWebClient = chartApiWebClient;
    }

    @Autowired(required = false)
    public void setRedisTemplate(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @PostConstruct
    public void init() {
        refreshIfNeeded();
    }

    /** 1분마다 확인 (발급은 토큰이 없거나 만료가 가까울 때만) */
    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    public void scheduledRefresh() {
        refreshIfNeeded();
    }

    public String getAccessToken() {
        return accessToken;
    }

    synchronized void refreshIfNeeded() {
        Instant now = clock.instant();
        if (usable(expiresAt, now) && accessToken != null) {
            return;
        }
        if (loadShared(now)) {
            return;
        }
        if (now.isBefore(nextAttemptAt)) {
            return;
        }

        String lockValue = UUID.randomUUID().toString();
        Boolean locked = tryLock(lockValue);
        if (Boolean.FALSE.equals(locked)) {
            log.info("ChartApi accessToken 은 다른 서버가 발급 중. 다음 확인 때 공유 토큰을 읽음");
            return;
        }
        try {
            issue(now);
        } finally {
            if (Boolean.TRUE.equals(locked)) {
                unlock(lockValue);
            }
        }
    }

    private void issue(Instant now) {
        log.info("ChartApi accessToken 발급 시도. time={}", now);
        try {
            ChartApiTokenResponse response = chartApiWebClient.post()
                    .uri("/oauth2/tokenP")
                    .header(HttpHeaders.CONTENT_TYPE, "application/json; charset=utf-8")
                    .bodyValue(ChartApiTokenRequest.of(appKey, appSecret))
                    .retrieve()
                    .bodyToMono(ChartApiTokenResponse.class)
                    // 외부 API 무응답 시 기동(@PostConstruct)이 멈추지 않도록 제한
                    .block(Duration.ofSeconds(10));

            if (response == null || response.access_token() == null) {
                log.error("ChartApi accessToken 발급 실패: 응답이 비어있음");
                onFailure(now);
                return;
            }

            Instant expiry = expiryOf(response, now);
            this.accessToken = response.access_token();
            this.expiresAt = expiry;
            consecutiveFailures = 0;
            nextAttemptAt = Instant.EPOCH;
            share(response.access_token(), expiry, now);
            log.info("ChartApi accessToken 갱신 완료. expiredAt={}", response.access_token_token_expired());

        } catch (WebClientResponseException e) {
            log.error("ChartApi accessToken 발급 실패. status={}, body={}",
                    e.getStatusCode(), e.getResponseBodyAsString());
            onFailure(now);
        } catch (Exception e) {
            log.error("ChartApi accessToken 발급 중 오류 발생", e);
            onFailure(now);
        }
    }

    /** 실패할 때마다 대기 시간을 두 배로 (1분 → 2분 → 4분 … 최대 30분) */
    private void onFailure(Instant now) {
        consecutiveFailures++;
        long minutes = MIN_BACKOFF.toMinutes() << Math.min(consecutiveFailures - 1, 5);
        Duration backoff = Duration.ofMinutes(Math.min(minutes, MAX_BACKOFF.toMinutes()));
        nextAttemptAt = now.plus(backoff);
        log.warn("ChartApi accessToken 재시도 예정. failures={}, nextAttemptAt={}", consecutiveFailures, nextAttemptAt);
    }

    private static boolean usable(Instant expiry, Instant now) {
        return expiry != null && now.isBefore(expiry.minus(REFRESH_BEFORE));
    }

    /** 만료 시각: 응답의 만료 일시(한국 시간) → expires_in(초) → 기본 23시간 */
    static Instant expiryOf(ChartApiTokenResponse response, Instant now) {
        if (response.access_token_token_expired() != null) {
            try {
                return LocalDateTime.parse(response.access_token_token_expired(), EXPIRED_FORMAT).atZone(KST).toInstant();
            } catch (DateTimeParseException ignored) {
                // 아래 순서로
            }
        }
        if (response.expires_in() != null && response.expires_in() > 0) {
            return now.plusSeconds(response.expires_in());
        }
        return now.plus(DEFAULT_VALIDITY);
    }

    // ---- Redis 공유 (실패해도 이 서버 동작은 계속) ----

    private boolean loadShared(Instant now) {
        if (redisTemplate == null) {
            return false;
        }
        try {
            String value = redisTemplate.opsForValue().get(REDIS_TOKEN_KEY);
            if (value == null) {
                return false;
            }
            int sep = value.lastIndexOf('|');
            if (sep <= 0) {
                return false;
            }
            Instant expiry = Instant.ofEpochMilli(Long.parseLong(value.substring(sep + 1)));
            if (!usable(expiry, now)) {
                return false;
            }
            this.accessToken = value.substring(0, sep);
            this.expiresAt = expiry;
            consecutiveFailures = 0;
            nextAttemptAt = Instant.EPOCH;
            log.info("ChartApi accessToken 공유 토큰 사용. expiresAt={}", expiry);
            return true;
        } catch (DataAccessException | NumberFormatException e) {
            log.warn("ChartApi 공유 토큰 읽기 실패", e);
            return false;
        }
    }

    private void share(String token, Instant expiry, Instant now) {
        if (redisTemplate == null) {
            return;
        }
        Duration ttl = Duration.between(now, expiry);
        if (ttl.isNegative() || ttl.isZero()) {
            return;
        }
        try {
            redisTemplate.opsForValue().set(REDIS_TOKEN_KEY, token + "|" + expiry.toEpochMilli(), ttl);
        } catch (DataAccessException e) {
            log.warn("ChartApi 공유 토큰 저장 실패", e);
        }
    }

    /** true: 락 잡음, false: 다른 서버가 발급 중, null: Redis 없음·오류 → 혼자 발급 */
    private Boolean tryLock(String lockValue) {
        if (redisTemplate == null) {
            return null;
        }
        try {
            return redisTemplate.opsForValue().setIfAbsent(REDIS_LOCK_KEY, lockValue, LOCK_TTL);
        } catch (DataAccessException e) {
            log.warn("ChartApi 토큰 발급 락 실패. 이 서버가 발급", e);
            return null;
        }
    }

    private void unlock(String lockValue) {
        try {
            if (lockValue.equals(redisTemplate.opsForValue().get(REDIS_LOCK_KEY))) {
                redisTemplate.delete(REDIS_LOCK_KEY);
            }
        } catch (DataAccessException e) {
            log.warn("ChartApi 토큰 발급 락 해제 실패 (TTL 로 풀림)", e);
        }
    }
}
