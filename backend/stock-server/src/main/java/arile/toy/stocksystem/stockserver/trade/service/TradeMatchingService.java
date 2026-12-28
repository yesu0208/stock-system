package arile.toy.stocksystem.stockserver.trade.service;

import arile.toy.stocksystem.stockserver.exception.OrderNotFoundException;
import arile.toy.stocksystem.stockserver.external.stock.message.TradePriceTickMessage;
import arile.toy.stocksystem.stockserver.lock.StockLockRegistry;
import arile.toy.stocksystem.stockserver.order.dto.OrderDto;
import arile.toy.stocksystem.stockserver.order.dto.OrderQueueRegistry;
import arile.toy.stocksystem.stockserver.order.dto.OrderStatus;
import arile.toy.stocksystem.stockserver.order.dto.OrderType;
import arile.toy.stocksystem.stockserver.order.dto.StockServerOrderResponseMessage;
import arile.toy.stocksystem.stockserver.order.repository.StockServerOrderResponseRepository;
import arile.toy.stocksystem.stockserver.order.service.QueuePositionBroadcastService;
import arile.toy.stocksystem.stockserver.trade.dto.TradeResult;
import arile.toy.stocksystem.stockserver.trade.event.TradeResponseEvent;
import arile.toy.stocksystem.stockserver.trade.event.publisher.TradeResponseEventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.concurrent.locks.ReentrantLock;

@Service
@RequiredArgsConstructor
@Slf4j
public class TradeMatchingService {

    private final StockLockRegistry stockLockRegistry;
    private final OrderQueueRegistry orderQueueRegistry;
    private final TradeExecutionService tradeExecutionService;
    private final StockServerOrderResponseRepository stockServerOrderResponseRepository;
    private final TradeResponseEventPublisher tradeResponseEventPublisher;
    private final QueuePositionBroadcastService queuePositionBroadcastService;

    public void getExternalTickMessageAndTrade(TradePriceTickMessage tradePriceTickMessage) {
        ReentrantLock lock = stockLockRegistry.lock(tradePriceTickMessage.stockCode());

        lock.lock();
        try {
            matchAndExecuteWithinLock(tradePriceTickMessage);
        } finally {
            lock.unlock();
        }
    }

    private void matchAndExecuteWithinLock(TradePriceTickMessage tick) {

        String stockCode = tick.stockCode();
        int tradePrice = tick.curPrice();
        int leftQuantity = tick.tradingVolumeTick();
        String tradingType = tick.tradingType();

        switch (tradingType) {
            case "1" -> {
                if (matchAndExecuteSellSide(stockCode, tradePrice, leftQuantity)) {
                    broadcastQueuePosition(stockCode, OrderType.SELL);
                }
            }
            case "5" -> {
                if (matchAndExecuteBuySide(stockCode, tradePrice, leftQuantity)) {
                    broadcastQueuePosition(stockCode, OrderType.BUY);
                }
            }
            case "3", "" -> {
                if (matchAndExecuteCallAuction(stockCode, tradePrice, leftQuantity)) {
                    broadcastQueuePosition(stockCode, OrderType.BUY);
                    broadcastQueuePosition(stockCode, OrderType.SELL);
                }
            }
        }
    }

    private boolean matchAndExecuteSellSide(String stockCode, int tradePrice, int leftQuantity) {

        boolean executed = false;

        while (leftQuantity > 0) {

            var sell = orderQueueRegistry.pollSell(stockCode);

            if (sell == null) return executed;

            if (sell.orderPrice() > tradePrice) {
                orderQueueRegistry.orderEnqueue(sell);
                return executed;
            }

            int executable = Math.min(leftQuantity, sell.remainingQuantity());

            TradeResult tradeResult;
            try {
                tradeResult = tradeExecutionService.executeSellTrade(sell, tradePrice, executable);
            } catch (OrderNotFoundException e) {
                // DB 에 없는 유령 주문: 큐에 되돌리지 않고 버림 (되돌리면 매 틱 같은 실패로 이 쪽 매칭이 막힘)
                log.error("Dropping ghost order not found in DB. orderId={}", sell.orderId(), e);
                continue;
            } catch (Exception e) {
                // 체결 트랜잭션 실패(롤백): 꺼낸 주문을 대기열로 되돌리고 이번 틱 매칭 중단
                log.error("Sell trade execution failed. orderId={}", sell.orderId(), e);
                orderQueueRegistry.orderEnqueue(sell);
                return executed;
            }

            if (tradeResult == null) {
                log.info("skip canceled order.");
                continue;
            }

            tradeResponseEventPublisher.publish(TradeResponseEvent.fromEntity(tradeResult.tradeEntity()));

            // 실제 체결 수량·남은 수량은 DB 기준 결과값을 씀 (요청 수량보다 줄었을 수 있음)
            finalizeOrderAfterExecution(sell, tradeResult.remainingQuantity());
            executed = true;

            leftQuantity -= tradeResult.executedQuantity();
        }
        return executed;
    }

    private boolean matchAndExecuteBuySide(String stockCode, int tradePrice, int leftQuantity) {

        boolean executed = false;

        while (leftQuantity > 0) {

            var buy = orderQueueRegistry.pollBuy(stockCode);

            if (buy == null) return executed;

            if (buy.orderPrice() < tradePrice) {
                orderQueueRegistry.orderEnqueue(buy);
                return executed;
            }

            int executable = Math.min(leftQuantity, buy.remainingQuantity());

            TradeResult tradeResult;
            try {
                tradeResult = tradeExecutionService.executeBuyTrade(buy, tradePrice, executable);
            } catch (OrderNotFoundException e) {
                // DB 에 없는 유령 주문: 큐에 되돌리지 않고 버림 (되돌리면 매 틱 같은 실패로 이 쪽 매칭이 막힘)
                log.error("Dropping ghost order not found in DB. orderId={}", buy.orderId(), e);
                continue;
            } catch (Exception e) {
                // 체결 트랜잭션 실패(롤백): 꺼낸 주문을 대기열로 되돌리고 이번 틱 매칭 중단
                log.error("Buy trade execution failed. orderId={}", buy.orderId(), e);
                orderQueueRegistry.orderEnqueue(buy);
                return executed;
            }

            if (tradeResult == null) {
                log.info("skip canceled order.");
                continue;
            }

            tradeResponseEventPublisher.publish(TradeResponseEvent.fromEntity(tradeResult.tradeEntity()));

            // 실제 체결 수량·남은 수량은 DB 기준 결과값을 씀 (요청 수량보다 줄었을 수 있음)
            finalizeOrderAfterExecution(buy, tradeResult.remainingQuantity());
            executed = true;

            leftQuantity -= tradeResult.executedQuantity();
        }
        return executed;
    }

    private boolean matchAndExecuteCallAuction(String stockCode, int tradePrice, int leftQuantity) {

        boolean executed = false;

        while (leftQuantity > 0) {

            var buy = orderQueueRegistry.pollBuy(stockCode);
            var sell = orderQueueRegistry.pollSell(stockCode);

            if (buy == null || sell == null) {
                if (buy != null) orderQueueRegistry.orderEnqueue(buy);
                if (sell != null) orderQueueRegistry.orderEnqueue(sell);
                break;
            }

            if (buy.orderPrice() < tradePrice || sell.orderPrice() > tradePrice) {
                orderQueueRegistry.orderEnqueue(buy);
                orderQueueRegistry.orderEnqueue(sell);
                break;
            }

            int executable = Math.min(
                    leftQuantity,
                    Math.min(buy.remainingQuantity(), sell.remainingQuantity())
            );

            TradeResult sellResult;
            try {
                sellResult = tradeExecutionService.executeSellTrade(sell, tradePrice, executable);
            } catch (OrderNotFoundException e) {
                // 유령 매도 주문은 버리고, 매수는 대기열로 되돌린 뒤 다음 쌍으로
                log.error("Dropping ghost order not found in DB. orderId={}", sell.orderId(), e);
                orderQueueRegistry.orderEnqueue(buy);
                continue;
            } catch (Exception e) {
                // 매도 체결 실패(롤백): 아직 체결 전인 매수·매도 모두 대기열로 되돌리고 중단
                log.error("Call auction sell execution failed. orderId={}", sell.orderId(), e);
                orderQueueRegistry.orderEnqueue(buy);
                orderQueueRegistry.orderEnqueue(sell);
                break;
            }

            if (sellResult != null) {
                tradeResponseEventPublisher.publish(TradeResponseEvent.fromEntity(sellResult.tradeEntity()));
                // DB 기준 남은 수량, 매수는 실제 매도 체결 수량만큼만
                finalizeOrderAfterExecution(sell, sellResult.remainingQuantity());
                executable = sellResult.executedQuantity();
                executed = true;
            } else {
                log.info("skip canceled order.");
            }

            TradeResult buyResult;
            try {
                buyResult = tradeExecutionService.executeBuyTrade(buy, tradePrice, executable);
            } catch (OrderNotFoundException e) {
                // 유령 매수 주문은 버림
                log.error("Dropping ghost order not found in DB. orderId={}", buy.orderId(), e);
                leftQuantity -= executable;
                continue;
            } catch (Exception e) {
                // 매수 체결 실패(롤백): 매도는 이미 처리됐으므로 매수만 대기열로 되돌리고 중단
                log.error("Call auction buy execution failed. orderId={}", buy.orderId(), e);
                orderQueueRegistry.orderEnqueue(buy);
                break;
            }

            if (buyResult != null) {
                tradeResponseEventPublisher.publish(TradeResponseEvent.fromEntity(buyResult.tradeEntity()));
                finalizeOrderAfterExecution(buy, buyResult.remainingQuantity());
                executed = true;
            } else {
                log.info("skip canceled order.");
            }

            leftQuantity -= executable;
        }
        return executed;
    }

    private void finalizeOrderAfterExecution(OrderDto order, int remainingQuantity) {

        if (remainingQuantity > 0) {

            orderQueueRegistry.orderEnqueue(
                    new OrderDto(
                            order.orderId(),
                            order.username(),
                            order.stockCode(),
                            order.orderType(),
                            order.leverageRatio(),
                            order.orderPrice(),
                            order.orderQuantity(),
                            remainingQuantity,
                            OrderStatus.PARTIAL,
                            order.orderTime(),
                            order.orderExecutionType(),
                            order.origin(),
                            order.originId()
                    )
            );
        }

        // 이하 체결 커밋 이후의 부가 작업: 실패해도 매칭을 중단하지 않음 (체결 결과는 이미 DB에 반영됨)
        try {
            if (remainingQuantity == 0) {
                stockServerOrderResponseRepository.delete(
                        order.username(),
                        order.orderId()
                );
            } else {
                stockServerOrderResponseRepository.update(
                        order.username(),
                        order.orderId(),
                        StockServerOrderResponseMessage.of(
                                order.orderId(),
                                order.username(),
                                order.stockCode(),
                                order.orderType(),
                                order.leverageRatio(),
                                order.orderPrice(),
                                order.orderQuantity(),
                                remainingQuantity,
                                order.orderTime(),
                                order.orderExecutionType(),
                                order.origin(),
                                order.originId()
                        )
                );
            }
        } catch (Exception e) {
            log.warn("Order response update failed after trade. orderId={}", order.orderId(), e);
        }
    }

    private void broadcastQueuePosition(String stockCode, OrderType orderType) {
        try {
            queuePositionBroadcastService.broadcast(stockCode, orderType);
        } catch (Exception e) {
            log.warn("Queue position broadcast failed after trade. stockCode={}, orderType={}", stockCode, orderType, e);
        }
    }
}
