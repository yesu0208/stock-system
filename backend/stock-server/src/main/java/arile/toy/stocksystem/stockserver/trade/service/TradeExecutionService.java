package arile.toy.stocksystem.stockserver.trade.service;

import arile.toy.stocksystem.stockserver.exception.OrderNotFoundException;
import arile.toy.stocksystem.stockserver.order.dto.OrderDto;
import arile.toy.stocksystem.stockserver.order.dto.OrderOrigin;
import arile.toy.stocksystem.stockserver.order.dto.OrderStatus;
import arile.toy.stocksystem.stockserver.order.entity.OrderEntity;
import arile.toy.stocksystem.stockserver.order.repository.OrderRepository;
import arile.toy.stocksystem.stockserver.otoco.service.OtocoOrderLifecycleListener;
import arile.toy.stocksystem.stockserver.trade.dto.TradeResult;
import arile.toy.stocksystem.stockserver.trade.dto.TradeType;
import arile.toy.stocksystem.stockserver.trade.entity.TradeEntity;
import arile.toy.stocksystem.stockserver.trade.event.TradeExecutedEvent;
import arile.toy.stocksystem.stockserver.trade.event.publisher.TradeResponseEventPublisher;
import arile.toy.stocksystem.stockserver.trade.outbox.service.TradeOutboxRecorder;
import arile.toy.stocksystem.stockserver.trade.repository.TradeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class TradeExecutionService {

    private final TradeRepository tradeRepository;
    private final OrderRepository orderRepository;
    private final TradeResponseEventPublisher tradeResponseEventPublisher;
    private final TradeOutboxRecorder tradeOutboxRecorder;
    private final OtocoOrderLifecycleListener otocoOrderLifecycleListener;

    @Transactional
    public TradeResult executeBuyTrade(OrderDto buyOrderDto, int tradePrice, int executable) {
        return execute(buyOrderDto, tradePrice, executable, TradeType.BUY);
    }

    @Transactional
    public TradeResult executeSellTrade(OrderDto sellOrderDto, int tradePrice, int executable) {
        return execute(sellOrderDto, tradePrice, executable, TradeType.SELL);
    }

    private TradeResult execute(OrderDto orderDto, int tradePrice, int executable, TradeType tradeType) {

        OrderEntity orderEntity = orderRepository.findByIdForUpdate(orderDto.orderId())
                .orElseThrow(() -> new OrderNotFoundException(orderDto.orderId()));   // 유령 주문 구분

        if (orderEntity.getOrderStatus() != OrderStatus.OPEN &&
                orderEntity.getOrderStatus() != OrderStatus.PARTIAL) {
            return null;
        }

        // 체결 수량은 잠근 DB 엔티티의 잔량을 넘지 못하게 함
        // (메모리 DTO 의 잔량을 쓰면 큐에 같은 주문이 두 개 들어가거나 DTO 가 낡았을 때 초과 체결된다)
        int entityRemaining = orderEntity.getRemainingQuantity();
        if (executable > entityRemaining) {
            log.warn("Executable capped by DB remaining quantity. orderId={}, requested={}, dbRemaining={}, dtoRemaining={}",
                    orderDto.orderId(), executable, entityRemaining, orderDto.remainingQuantity());
            executable = entityRemaining;
        }
        if (executable <= 0) {
            return null;
        }

        // 매수 주문일 때만 의미 있음: 이번 체결분에 정확히 배분될 예약 수수료를
        // OrderEntity에 저장된 remainingReservedFee에서 소진(재계산 없이)
        Long reservedFeeConsumed = tradeType == TradeType.BUY
                ? orderEntity.consumeReservedFee(executable)
                : null;

        // 레버리지 매수 주문일 때만 의미 있음: 이번 체결분에 정확히 배분될
        // 개시증거금을 remainingReservedMargin에서 소진(재계산 없이)
        Long reservedMarginConsumed = tradeType == TradeType.BUY && !orderEntity.getLeverageRatio().isSpot()
                ? orderEntity.consumeReservedMargin(executable)
                : null;

        TradeEntity tradeEntity = tradeRepository.save(
                TradeEntity.of(orderDto.orderId(), orderDto.username(),
                        orderDto.stockCode(), tradeType, tradePrice, executable,
                        orderDto.leverageRatio(),
                        orderDto.origin(), orderDto.originId())
        );
        // 남은 수량도 DB 엔티티 기준
        int remainingQuantity = entityRemaining - executable;
        orderEntity.setOrderStatus(remainingQuantity > 0 ? OrderStatus.PARTIAL : OrderStatus.FILLED);
        orderEntity.setRemainingQuantity(remainingQuantity);
        orderRepository.save(orderEntity);

        // OTOCO 진입 주문일 때만 OTOCO 쪽 처리 (모든 체결마다 OTOCO 테이블을 FOR UPDATE 로 조회하지 않게)
        if (orderDto.origin() == OrderOrigin.OTOCO_ENTRY) {
            if (orderEntity.getOrderStatus() == OrderStatus.FILLED) {
                otocoOrderLifecycleListener.onOrderFilled(orderEntity.getOrderId());
            } else {
                // 완전체결 전 부분체결이 일어날 때마다 OTOCO 쪽에 잔량 갱신을 알림
                otocoOrderLifecycleListener.onOrderPartiallyFilled(orderEntity.getOrderId(), remainingQuantity);
            }
        }

        tradeOutboxRecorder.record(
                TradeExecutedEvent.of(
                        tradeEntity.getTradeId(), orderDto.orderId(), orderDto.username(),
                        orderDto.stockCode(), tradeType, orderDto.leverageRatio(),
                        orderDto.orderPrice(), tradePrice, executable,
                        reservedFeeConsumed,
                        reservedMarginConsumed
                )
        );

        return TradeResult.of(tradeEntity, remainingQuantity);
    }
}
