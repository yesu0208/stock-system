package arile.toy.stocksystem.bffserver.user.notifier;

import arile.toy.stocksystem.bffserver.config.RestClientConfig;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
@RequiredArgsConstructor
public class SlackNotifier {

    // 연결 2초·읽기 3초 (Slack 이 멈춰도 전송 스레드가 무기한 기다리지 않게)
    private final RestClient restClient = RestClient.builder()
            .requestFactory(RestClientConfig.requestFactory(Duration.ofSeconds(2), Duration.ofSeconds(3)))
            .build();
    private final SlackAlertThrottle throttle;

    /**
     * 전송 전용 스레드 (큐 상한 100, 넘치면 버림)
     * 요청 스레드(에러 응답)·커밋 후 콜백(회원가입)이 Slack 응답을 기다리지 않게 따로 보냄
     * 빈(Bean)으로 등록하지 않음 — Executor 빈이 생기면 Spring Boot 기본 applicationTaskExecutor 가 빠짐
     */
    private final Executor executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(100),
            Thread.ofPlatform().name("slack-notifier-", 0).daemon(true).factory(),
            new ThreadPoolExecutor.AbortPolicy());

    @Value("${slack.webhook-url}")
    private String webhookUrl;

    private static final DateTimeFormatter FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Seoul"));

    private boolean isDisabled() {
        return webhookUrl == null || webhookUrl.isBlank() || webhookUrl.startsWith("test-");
    }

    public void notifySignUp(String username, String nickname, Instant createdDateTime) {
        if (isDisabled()) {
            log.debug("Slack webhook 비활성화 상태(test 프로필 등). 알림 생략. username={}", username);
            return;
        }

        String text = """
                :tada: *새 회원가입*
                • 아이디: `%s`
                • 닉네임: `%s`
                • 가입시각: %s
                """.formatted(username, nickname, FORMATTER.format(createdDateTime));

        send(text);
    }

    public void notifyServerError(String path, Exception exception) {
        if (isDisabled()) return;

        String errorKey = exception.getClass().getSimpleName();
        if (!throttle.shouldSend(errorKey)) {
            log.debug("Slack 알림 억제됨 (1분 내 동일 에러). errorType={}", errorKey);
            return;
        }

        String text = """
                :rotating_light: *서버 에러 발생*
                • 경로: `%s`
                • 타입: `%s`
                • 메시지: %s
                """.formatted(path, errorKey, exception.getMessage());

        send(text);
    }

    // 전송은 전용 스레드에서, 실패해도 호출부(에러 응답·회원가입)에 영향 없음
    private void send(String text) {
        try {
            executor.execute(() -> post(text));
        } catch (RejectedExecutionException e) {
            log.warn("Slack notification dropped (queue full or shutting down).");
        }
    }

    private void post(String text) {
        try {
            restClient.post()
                    .uri(webhookUrl)
                    .body(Map.of("text", text))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException e) {
            log.warn("Slack notification failed. reason={}", e.getMessage());
        }
    }

    @PreDestroy
    void shutdown() {
        if (executor instanceof ExecutorService service) {
            service.shutdown();
        }
    }
}
