package arile.toy.stocksystem.bffserver.admin.corporate;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import arile.toy.stocksystem.bffserver.market.phase.BffServerMarketPhase;
import arile.toy.stocksystem.bffserver.market.phase.BffServerMarketPhaseRegistry;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Map;

/**
 * 관리자 기업 행위 입력 (ROLE_ADMIN, 접근 기록 AdminAuditInterceptor)
 *  POST /api/v1/admin/corporate-actions/split     액면분할·병합 (fromShares 주 → toShares 주, 단주는 cashPricePerNewShare 로 현금)
 *  POST /api/v1/admin/corporate-actions/dividend  현금 배당 (1주당 amountPerShare 원, 원천징수 15.4%)
 * 장이 모두 끝났을 때만 받음 — 그날 정산(미체결 정리) 완료 확인과 실제 반영은 account-server
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/admin/corporate-actions")
@RequiredArgsConstructor
public class CorporateActionAdminController {

    public record SplitRequest(
            @NotBlank @Size(max = 100) String actionId,
            @Pattern(regexp = "^\\d{6}$") String stockCode,
            @Min(1) int fromShares,
            @Min(1) int toShares,
            @Min(0) long cashPricePerNewShare) {
    }

    public record DividendRequest(
            @NotBlank @Size(max = 100) String actionId,
            @Pattern(regexp = "^\\d{6}$") String stockCode,
            @Min(1) long amountPerShare) {
    }

    private final RestClient restClient;
    private final BffServerMarketPhaseRegistry marketPhaseRegistry;

    @Value("${account-api.base-url}")
    private String baseUrl;

    @PostMapping("/split")
    public ResponseEntity<Map<String, Object>> split(@Valid @RequestBody SplitRequest request) {
        return ResponseEntity.ok(forward("/internal/corporate-actions/split", request));
    }

    @PostMapping("/dividend")
    public ResponseEntity<Map<String, Object>> dividend(@Valid @RequestBody DividendRequest request) {
        return ResponseEntity.ok(forward("/internal/corporate-actions/dividend", request));
    }

    private Map<String, Object> forward(String path, Object body) {
        if (marketPhaseRegistry.getGlobalPhase() != BffServerMarketPhase.CLOSED) {
            throw new ClientErrorException(HttpStatus.CONFLICT, "기업 행위는 장이 모두 끝난 뒤(20:00 이후)에만 반영할 수 있습니다.");
        }
        try {
            Map<String, Object> result = restClient.post()
                    .uri(baseUrl + path)
                    .body(body)
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {});
            log.info("Corporate action forwarded. path={}, result={}", path, result);
            return result == null ? Map.of() : result;
        } catch (HttpClientErrorException.Conflict e) {
            throw new ClientErrorException(HttpStatus.CONFLICT, "지금은 정산 작업 중입니다. 잠시 후 다시 시도해 주세요.");
        } catch (HttpClientErrorException.BadRequest e) {
            throw new ClientErrorException(HttpStatus.BAD_REQUEST, "입력값을 확인해 주세요: " + e.getResponseBodyAsString());
        } catch (RestClientException e) {
            log.error("Corporate action failed. path={}", path, e);
            throw new ClientErrorException(HttpStatus.SERVICE_UNAVAILABLE, "기업 행위 반영에 실패했습니다. 잠시 후 다시 시도해 주세요.");
        }
    }
}
