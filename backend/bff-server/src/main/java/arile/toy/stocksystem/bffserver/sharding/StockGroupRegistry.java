package arile.toy.stocksystem.bffserver.sharding;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class StockGroupRegistry {

    private final StockGroupProperties stockGroupProperties;

    private final Map<String, String> stockCodeToGroup = new HashMap<>();

    @PostConstruct
    public void init() {
        stockGroupProperties.getGroups().forEach((group, stockCodes) ->
                stockCodes.forEach(stockCode ->
                        stockCodeToGroup.put(stockCode, group)
                )
        );
    }

    /** 이 종목의 주문을 받는지 (stock-groups 설정에 있는지) */
    public boolean isTradable(String stockCode) {
        return stockCode != null && stockCodeToGroup.containsKey(stockCode);
    }

    public String resolveGroup(String stockCode) {
        String group = stockCodeToGroup.get(stockCode);
        if (group == null) {
            throw new ClientErrorException(HttpStatus.BAD_REQUEST, "지원하지 않는 종목입니다.");
        }
        return group;
    }
}
