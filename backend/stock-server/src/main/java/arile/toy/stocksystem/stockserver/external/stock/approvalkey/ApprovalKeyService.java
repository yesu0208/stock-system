package arile.toy.stocksystem.stockserver.external.stock.approvalkey;

import arile.toy.stocksystem.stockserver.exception.ApprovalKeyIssuanceException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class ApprovalKeyService {

    @Value("${api.app-key}")
    private String appKey;

    @Value("${api.app-secret}")
    private String appSecret;

    @Value("${api.approval-key-url}")
    private String approvalKeyUrl;

    private final RestClient restClient;

    /** 승인키 재사용: KIS 유효기간 24시간 → 12시간 동안 같은 키로 재연결 */
    static final Duration CACHE_TTL = Duration.ofHours(12);
    private String cachedKey;
    private Instant cachedAt;
    Clock clock = Clock.systemUTC();

    /**
     * 캐시된 승인키 (없거나 12시간 지났으면 새로 발급)
     * 재연결(5초마다 시도)할 때마다 발급하지 않음 — 같은 앱키로 다시 발급하면 앞선 키가 무효가 됨
     */
    public synchronized String getApprovalKey() {
        Instant now = clock.instant();
        if (cachedKey != null && cachedAt != null && now.isBefore(cachedAt.plus(CACHE_TTL))) {
            return cachedKey;
        }
        String key = issueApprovalKey();
        cachedKey = key;
        cachedAt = now;
        return key;
    }

    /** KIS 가 승인키를 거절했거나 연결이 계속 실패할 때 → 다음 연결에서 새로 발급 */
    public synchronized void invalidate() {
        cachedKey = null;
        cachedAt = null;
    }

    public String issueApprovalKey() {

        ApprovalKeyResponse approvalKeyResponse = restClient
                .post()
                .uri(approvalKeyUrl)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "grant_type", "client_credentials",
                        "appkey", appKey,
                        "secretkey", appSecret
                ))
                .retrieve()
                .body(ApprovalKeyResponse.class);


        if (approvalKeyResponse == null || approvalKeyResponse.approvalKey() == null) {
            throw new ApprovalKeyIssuanceException("approval_key issue failed.");
        }

        log.info("approval_key issue success.");
        return approvalKeyResponse.approvalKey();
    }
}
