package arile.toy.stocksystem.bffserver.leverage.liquidation.client;

import arile.toy.stocksystem.bffserver.history.client.HistoryUriBuilder;
import arile.toy.stocksystem.bffserver.leverage.liquidation.dto.LiquidationHistoryResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;

@Component
@RequiredArgsConstructor
@Slf4j
public class LiquidationHistoryApiClient {

    private final RestClient restClient;

    @Value("${account-api.base-url}")
    private String baseUrl;

    /** 조회 개수는 1~100으로 제한 (HistoryUriBuilder, 다른 이력 조회와 동일한 기준) */
    public LiquidationHistoryResponse getHistory(String username, int page, int size) {
        try {
            URI uri = HistoryUriBuilder.build(baseUrl, "/internal/leverage/" + username + "/liquidations", page, size);

            return restClient.get().uri(uri).retrieve().body(LiquidationHistoryResponse.class);
        } catch (RestClientException e) {
            log.warn("Liquidation history API call failed. username={}", username, e);
            return null;
        }
    }
}
