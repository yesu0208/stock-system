package arile.toy.stocksystem.bffserver.rank.client;

import arile.toy.stocksystem.bffserver.history.client.HistoryUriBuilder;
import arile.toy.stocksystem.bffserver.rank.dto.RankHistoryResponse;
import arile.toy.stocksystem.bffserver.rank.dto.RankResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
@Slf4j
public class RankApiClient {

    private final RestClient restClient;

    @Value("${account-api.base-url}")
    private String baseUrl;

    public RankResponse getRank(String username) {
        try {
            return restClient.get()
                    .uri(baseUrl + "/internal/ranks/{username}", username)
                    .retrieve()
                    .body(RankResponse.class);
        } catch (RestClientException e) {
            log.warn("Rank API call failed. username={}", username, e);
            return null;
        }
    }

    /**
     * 전체 사용자 랭크를 한 번에 (관리자 사용자 목록용, 사용자마다 따로 부르지 않게)
     * 실패하면 빈 맵 → 목록은 랭크 없이 표시 (개별 조회 실패 때와 같음)
     */
    public Map<String, RankResponse> getAllRanks() {
        try {
            List<RankResponse> ranks = restClient.get()
                    .uri(baseUrl + "/internal/ranks")
                    .retrieve()
                    .body(new ParameterizedTypeReference<List<RankResponse>>() {});
            if (ranks == null) {
                return Map.of();
            }
            Map<String, RankResponse> byUsername = new HashMap<>();
            ranks.forEach(rank -> byUsername.put(rank.username(), rank));
            return byUsername;
        } catch (RestClientException e) {
            log.warn("Rank list API call failed.", e);
            return Map.of();
        }
    }

    /** 조회 개수는 1~100으로 제한 (HistoryUriBuilder, 다른 이력 조회와 동일한 기준) */
    public RankHistoryResponse getRankHistory(String username, int page, int size) {
        try {
            return restClient.get()
                    .uri(HistoryUriBuilder.build(baseUrl, "/internal/ranks/" + username + "/history", page, size))
                    .retrieve()
                    .body(RankHistoryResponse.class);
        } catch (RestClientException e) {
            log.warn("Rank history API call failed. username={}", username, e);
            return null;
        }
    }
}
