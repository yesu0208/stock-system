package arile.toy.stocksystem.stockserver.useraccount.client;

import arile.toy.stocksystem.stockserver.order.dto.LeverageRatio;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandOutboxEntity;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandRecorder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Component
@RequiredArgsConstructor
@Slf4j
public class AccountApiClient {

    /**
     * 호출 결과
     * SUCCESS = 반영됨, REJECTED = account-server 가 거절(잔액·수량 부족 등, 확정), UNKNOWN = 응답을 끝내 받지 못함
     */
    public enum CallResult {
        SUCCESS, REJECTED, UNKNOWN
    }

    /** 전송 오류 재시도 횟수: 같은 requestId 로 보내므로 account-server 에서 두 번 반영되지 않음 */
    static final int MAX_ATTEMPTS = 3;
    private static final long RETRY_BACKOFF_MILLIS = 200L;

    private final RestClient restClient;
    private final AccountCommandRecorder accountCommandRecorder;   // 결과를 모르는 예약 → 무효화 명령

    @Value("${account-api.base-url}")
    private String baseUrl;

    // ---------------------------------------------------------------- 예약 (동기)
    // 모든 예약에 requestId 를 붙이고, 응답을 못 받으면 같은 requestId 로 재시도
    //            끝내 결과를 모르면 무효화 명령을 outbox 에 남기고 실패로 처리 (예약금이 묶인 채 남지 않게)

    public boolean reserveCash(String username, long amount) {
        return reserveCash(username, amount, newRequestId("reserve-cash"));
    }

    public boolean reserveCash(String username, long amount, String requestId) {
        CallResult result = call("/internal/accounts/{username}/reserve-cash",
                body("amount", amount, "requestId", requestId), username);
        if (result == CallResult.UNKNOWN) {
            log.error("Reserve cash result unknown. Recording void. username={}, requestId={}", username, requestId);
            accountCommandRecorder.recordVoidCash(requestId, username, amount);
        }
        return result == CallResult.SUCCESS;
    }

    public boolean reserveStock(String username, String stockCode, int quantity) {
        return reserveStock(username, stockCode, quantity, newRequestId("reserve-stock"));
    }

    public boolean reserveStock(String username, String stockCode, int quantity, String requestId) {
        CallResult result = call("/internal/accounts/{username}/reserve-stock",
                body("stockCode", stockCode, "quantity", quantity, "requestId", requestId), username);
        if (result == CallResult.UNKNOWN) {
            log.error("Reserve stock result unknown. Recording void. username={}, requestId={}", username, requestId);
            accountCommandRecorder.recordVoidStock(requestId, username, stockCode, LeverageRatio.SPOT, quantity);
        }
        return result == CallResult.SUCCESS;
    }

    public boolean reserveLeverageStock(String username, String stockCode, String leverageRatio, int quantity) {
        return reserveLeverageStock(username, stockCode, leverageRatio, quantity, newRequestId("reserve-leverage-stock"));
    }

    public boolean reserveLeverageStock(String username, String stockCode, String leverageRatio, int quantity,
                                        String requestId) {
        CallResult result = call("/internal/accounts/{username}/reserve-leverage-stock",
                body("stockCode", stockCode, "leverageRatio", leverageRatio, "quantity", quantity, "requestId", requestId),
                username);
        if (result == CallResult.UNKNOWN) {
            log.error("Reserve leverage stock result unknown. Recording void. username={}, requestId={}", username, requestId);
            accountCommandRecorder.recordVoidStock(requestId, username, stockCode, LeverageRatio.valueOf(leverageRatio), quantity);
        }
        return result == CallResult.SUCCESS;
    }

    /** 현물·레버리지 구분해서 수량 예약 (호출부 공용) */
    public boolean reserveStock(String username, String stockCode, LeverageRatio leverageRatio, int quantity, String requestId) {
        LeverageRatio ratio = leverageRatio == null ? LeverageRatio.SPOT : leverageRatio;
        return ratio.isSpot()
                ? reserveStock(username, stockCode, quantity, requestId)
                : reserveLeverageStock(username, stockCode, ratio.name(), quantity, requestId);
    }

    // ---------------------------------------------------------------- outbox 명령 전송 (환불·무효화)
    // 환불은 더 이상 여기서 바로 하지 않음: AccountCommandRecorder 로 기록 → AccountCommandOutboxPublisher 가 이 메서드로 전송

    public CallResult send(AccountCommandOutboxEntity command) {
        String username = command.getUsername();
        return switch (command.getCommandType()) {
            case REFUND_CASH -> call("/internal/accounts/{username}/refund-cash",
                    body("amount", command.getAmount(), "requestId", command.getRequestId()), username);
            case REFUND_STOCK -> call("/internal/accounts/{username}/refund-stock",
                    body("stockCode", command.getStockCode(), "quantity", command.getQuantity(),
                            "requestId", command.getRequestId()), username);
            case REFUND_LEVERAGE_STOCK -> call("/internal/accounts/{username}/refund-leverage-stock",
                    body("stockCode", command.getStockCode(), "leverageRatio", command.getLeverageRatio(),
                            "quantity", command.getQuantity(), "requestId", command.getRequestId()), username);
            case VOID_CASH -> call("/internal/accounts/{username}/void-reservation",
                    body("requestId", reserveRequestIdOf(command), "type", "CASH",
                            "amount", command.getAmount()), username);
            case VOID_STOCK -> call("/internal/accounts/{username}/void-reservation",
                    body("requestId", reserveRequestIdOf(command), "type", "STOCK",
                            "stockCode", command.getStockCode(), "quantity", command.getQuantity()), username);
            case VOID_LEVERAGE_STOCK -> call("/internal/accounts/{username}/void-reservation",
                    body("requestId", reserveRequestIdOf(command), "type", "LEVERAGE_STOCK",
                            "stockCode", command.getStockCode(), "quantity", command.getQuantity(),
                            "leverageRatio", command.getLeverageRatio()), username);
        };
    }

    // ---------------------------------------------------------------- 바로 환불 (호출부를 outbox 로 옮기는 동안만 유지)

    /** @deprecated 환불은 {@link AccountCommandRecorder} 로 기록한다. 남은 호출부를 옮긴 뒤 삭제 */
    @Deprecated
    public boolean refundReservedCash(String username, long amount) {
        return call("/internal/accounts/{username}/refund-cash",
                body("amount", amount, "requestId", newRequestId("refund-cash")), username) == CallResult.SUCCESS;
    }

    /** @deprecated 환불은 {@link AccountCommandRecorder} 로 기록한다. 남은 호출부를 옮긴 뒤 삭제 */
    @Deprecated
    public boolean refundReservedStock(String username, String stockCode, int quantity) {
        return call("/internal/accounts/{username}/refund-stock",
                body("stockCode", stockCode, "quantity", quantity, "requestId", newRequestId("refund-stock")),
                username) == CallResult.SUCCESS;
    }

    /** @deprecated 환불은 {@link AccountCommandRecorder} 로 기록한다. 남은 호출부를 옮긴 뒤 삭제 */
    @Deprecated
    public boolean refundReservedLeverageStock(String username, String stockCode, String leverageRatio, int quantity) {
        return call("/internal/accounts/{username}/refund-leverage-stock",
                body("stockCode", stockCode, "leverageRatio", leverageRatio, "quantity", quantity,
                        "requestId", newRequestId("refund-leverage-stock")), username) == CallResult.SUCCESS;
    }

    // ---------------------------------------------------------------- 정산

    public void settle(Set<String> usernames) {
        try {
            restClient.post()
                    .uri(baseUrl + "/internal/accounts/settle")
                    .body(Map.of("usernames", usernames))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException e) {
            log.error("Account settle API call failed.", e);
        }
    }

    public void settleAll() {
        try {
            restClient.post()
                    .uri(baseUrl + "/internal/accounts/settle-all")
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException e) {
            log.error("Account settle-all API call failed.", e);
        }
    }

    // ----------------------------------------------------------------

    /**
     * 전송 오류(연결 실패·타임아웃·5xx)는 같은 본문(같은 requestId)으로 재시도,
     * 4xx 는 요청 자체가 잘못된 것이므로 거절로 확정
     */
    private CallResult call(String path, Map<String, Object> body, Object... uriVariables) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                BalanceCommandResponse response = restClient.post()
                        .uri(baseUrl + path, uriVariables)
                        .body(body)
                        .retrieve()
                        .body(BalanceCommandResponse.class);

                return response != null && response.success() ? CallResult.SUCCESS : CallResult.REJECTED;

            } catch (RestClientResponseException e) {
                if (e.getStatusCode().is4xxClientError()) {
                    log.error("Account API rejected request. path={}, status={}", path, e.getStatusCode(), e);
                    return CallResult.REJECTED;
                }
                log.warn("Account API server error. path={}, attempt={}/{}", path, attempt, MAX_ATTEMPTS, e);
            } catch (RestClientException e) {
                log.warn("Account API call failed. path={}, attempt={}/{}", path, attempt, MAX_ATTEMPTS, e);
            }
            sleepBeforeRetry(attempt);
        }
        return CallResult.UNKNOWN;
    }

    private static void sleepBeforeRetry(int attempt) {
        if (attempt >= MAX_ATTEMPTS) {
            return;
        }
        try {
            Thread.sleep(RETRY_BACKOFF_MILLIS * attempt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** null 값을 허용하는 본문 (Map.of 는 null 을 받지 않음) */
    private static Map<String, Object> body(Object... keyValues) {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private static String reserveRequestIdOf(AccountCommandOutboxEntity command) {
        String id = command.getRequestId();
        return id.endsWith(":void") ? id.substring(0, id.length() - ":void".length()) : id;
    }

    /** 호출부가 requestId 를 정하지 않은 예약용 (한 번의 예약 안에서 재시도는 같은 ID 사용) */
    public static String newRequestId(String prefix) {
        return prefix + ":" + UUID.randomUUID();
    }

    private record BalanceCommandResponse(boolean success) {
    }
}
