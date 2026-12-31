package arile.toy.stocksystem.stockserver.trailingstop.event.subscriber;

import arile.toy.stocksystem.stockserver.common.stream.AbstractRedisStreamConsumer;
import arile.toy.stocksystem.stockserver.market.phase.StockServerMarketPhaseRegistry;
import arile.toy.stocksystem.stockserver.market.state.StockTradingState;
import arile.toy.stocksystem.stockserver.order.dto.LeverageRatio;
import arile.toy.stocksystem.stockserver.order.validation.PreTradeCheckService;
import arile.toy.stocksystem.stockserver.trailingstop.dto.TrailingStopPriceCalculator;
import arile.toy.stocksystem.stockserver.trailingstop.dto.TrailingStopType;
import arile.toy.stocksystem.stockserver.trailingstop.event.StockServerTrailingStopRequestEvent;
import arile.toy.stocksystem.stockserver.trailingstop.event.publisher.TrailingStopResponseEventPublisher;
import arile.toy.stocksystem.stockserver.trailingstop.dto.TrailingStopResultCode;
import arile.toy.stocksystem.stockserver.trailingstop.service.TrailingStopService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;

@Service
@Slf4j
public class RedisTrailingStopRequestEventConsumer extends AbstractRedisStreamConsumer {

    private final TrailingStopService trailingStopService;
    private final StockServerMarketPhaseRegistry registry;
    private final TrailingStopResponseEventPublisher responseEventPublisher;

    public RedisTrailingStopRequestEventConsumer(
            RedisTemplate<String, Object> streamRedisTemplate,
            TrailingStopService trailingStopService,
            StockServerMarketPhaseRegistry registry,
            TrailingStopResponseEventPublisher responseEventPublisher,
            @Value("${redis.streams.trailing-stop.prefix}") String prefix,
            @Value("${redis.streams.trailing-stop.consumer-group}") String group,
            @Value("${server.group}") String stockGroup) {
        super(streamRedisTemplate, prefix + "-" + stockGroup, group,
                "TRAILING_STOP_CREATED", "trailingStop", "trailing-stop-dlq");
        this.trailingStopService = trailingStopService;
        this.registry = registry;
        this.responseEventPublisher = responseEventPublisher;
    }

    private PreTradeCheckService preTradeCheckService;   // 등록 사전 점검
    private StockTradingState stockTradingState;   // 서버 기준 현재가

    @Autowired
    public void setPreTradeCheckService(PreTradeCheckService preTradeCheckService) {
        this.preTradeCheckService = preTradeCheckService;
    }

    @Autowired
    public void setStockTradingState(StockTradingState stockTradingState) {
        this.stockTradingState = stockTradingState;
    }

    @Override
    protected void handle(MapRecord<String, Object, Object> record) {
        Map<Object, Object> value = record.getValue();

        String username = (String) value.get("username");
        String stockCode = (String) value.get("stockCode");
        String trailingStopTypeStr = (String) value.get("trailingStopType");

        TrailingStopType trailingStopType;
        try {
            trailingStopType = TrailingStopType.valueOf(trailingStopTypeStr.toUpperCase());
        } catch (IllegalArgumentException | NullPointerException e) {
            log.error("Invalid trailingStopType: {}", trailingStopTypeStr);
            return;
        }

        LeverageRatio leverageRatio;
        String leverageRatioStr = (String) value.get("leverageRatio");
        try {
            leverageRatio = leverageRatioStr == null
                    ? LeverageRatio.SPOT
                    : LeverageRatio.valueOf(leverageRatioStr.toUpperCase());
        } catch (IllegalArgumentException e) {
            log.error("Invalid leverageRatio: {}", leverageRatioStr);
            return;
        }

        Integer orderQuantity = parseInt(value.get("orderQuantity"));
        Double stopPercent = parseDouble(value.get("stopPercent"));
        Integer basePrice = parseInt(value.get("basePrice"));

        // 수량·비율·기준가는 트리거 가격·예약 금액 계산에 필요하므로, 없거나 잘못된 값이면 재시도하지 않고 건너뜀
        if (orderQuantity == null || stopPercent == null || basePrice == null) {
            log.error("Invalid trailing stop values. orderQuantity: {}, stopPercent: {}, basePrice: {}",
                    value.get("orderQuantity"), value.get("stopPercent"), value.get("basePrice"));
            return;
        }

        // 기준가는 클라이언트 값 대신 서버가 받은 마지막 체결가 (아직 체결 틱이 없으면 등록하지 않음)
        Optional<Integer> serverPrice = stockTradingState == null
                ? Optional.of(basePrice)
                : stockTradingState.lastTradePrice(stockCode);
        StockServerTrailingStopRequestEvent request = StockServerTrailingStopRequestEvent
                .of(username, stockCode, trailingStopType, orderQuantity, stopPercent,
                        serverPrice.orElse(basePrice), leverageRatio);

        if (registry.isClosed(stockCode)) {
            log.info("Market closed. Skip trailing stop for stockCode {}", stockCode);
            responseEventPublisher.publishError(request, TrailingStopResultCode.MARKET_CLOSED);
            return;
        }

        if (serverPrice.isEmpty()) {
            log.info("No trade price yet. Skip trailing stop for stockCode {}", stockCode);
            responseEventPublisher.publishError(request, TrailingStopResultCode.PRICE_UNAVAILABLE);
            return;
        }

        // 거래 차단·수량 상한·금액 상한 (주문 가격은 발동 때 서버가 정함)
        // 금액은 처음 발동가 × 수량: 매수는 발동가가 내려가기만 하므로 최대 금액(예약 금액과 같은 기준),
        // 매도는 가격이 오르면 발동가도 올라가므로 근사치
        if (preTradeCheckService != null) {
            int initialTriggerPrice = TrailingStopPriceCalculator.calcTrigger(
                    trailingStopType, request.basePrice(), stopPercent);
            var check = preTradeCheckService.checkQuantityAndAmount(stockCode, orderQuantity, initialTriggerPrice);
            if (!check.passed()) {
                responseEventPublisher.publishError(request, TrailingStopResultCode.fromOrderError(check.errorCode()));
                return;
            }
        }

        log.info("Processing trailing stop username: {} for stock {}", username, stockCode);

        trailingStopService.registerTrailingStop(request);
    }

    private Integer parseInt(Object raw) {
        if (raw == null) return null;
        try {
            return Integer.parseInt(raw.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Double parseDouble(Object raw) {
        if (raw == null) return null;
        try {
            return Double.parseDouble(raw.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
