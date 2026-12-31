package arile.toy.stocksystem.stockserver.trade.service;

import arile.toy.stocksystem.stockserver.exception.OrderNotFoundException;
import arile.toy.stocksystem.stockserver.external.stock.message.TradePriceTickMessage;
import arile.toy.stocksystem.stockserver.lock.StockLockRegistry;
import arile.toy.stocksystem.stockserver.market.state.StockTradingState.TickKind;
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

    /** 접속매매 틱으로 처리 (틱 종류를 모를 때) */
    public void getExternalTickMessageAndTrade(TradePriceTickMessage tradePriceTickMessage) {
        getExternalTickMessageAndTrade(tradePriceTickMessage, TickKind.CONTINUOUS);
    }

    /**
     * 체결 틱 한 건으로 우리 주문을 체결
     * @param kind 단일가 체결이면 체결가에 닿는 매수·매도를 각각, 접속매매면 체결 구분(1 매수·5 매도) 쪽만
     */
    public void getExternalTickMessageAndTrade(TradePriceTickMessage tradePriceTickMessage, TickKind kind) {
        if (kind == TickKind.OTHER) {
            return;
        }
        ReentrantLock lock = stockLockRegistry.lock(tradePriceTickMessage.stockCode());

        lock.lock();
        try {
            matchAndExecuteWithinLock(tradePriceTickMessage, kind);
        } finally {
            lock.unlock();
        }
    }

    private void matchAndExecuteWithinLock(TradePriceTickMessage tick, TickKind kind) {

        String stockCode = tick.stockCode();
        int tradePrice = tick.curPrice();
        int leftQuantity = tick.tradingVolumeTick();
        String tradingType = kind == TickKind.AUCTION ? "3" : tick.tradingType();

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
            // 단일가(시가·종가·VI 해제): 체결가에 닿는 매수·매도를 각각 시장 체결량 안에서 체결
            // 시장 물량과 체결하므로 우리 매수·매도가 둘 다 있어야 하는 것은 아님
            case "3" -> {
                boolean buys = matchAndExecuteBuySide(stockCode, tradePrice, leftQuantity);
                boolean sells = matchAndExecuteSellSide(stockCode, tradePrice, leftQuantity);
                if (buys) {
                    broadcastQueuePosition(stockCode, OrderType.BUY);
                }
                if (sells) {
                    broadcastQueuePosition(stockCode, OrderType.SELL);
                }
            }
        }
    }

    // 매칭은 최우선 주문을 '보기(peek)'만 하고, 체결 결과에 따라 주문장에서 빼거나 잔량만 고침
    // (꺼냈다 다시 넣지 않으므로 넣었다 빼기 반복이 없고, 그 사이 취소된 주문이 되살아나지 않음)
    private boolean matchAndExecuteSellSide(String stockCode, int tradePrice, int leftQuantity) {

        boolean executed = false;

        while (leftQuantity > 0) {

            OrderDto sell = orderQueueRegistry.peekSell(stockCode).orElse(null);

            // 대기 주문이 없거나 가장 싼 매도도 체결가보다 비싸면 종료 (주문장은 그대로)
            if (sell == null || sell.orderPrice() > tradePrice) return executed;

            int executable = Math.min(leftQuantity, sell.remainingQuantity());

            TradeResult tradeResult;
            try {
                tradeResult = tradeExecutionService.executeSellTrade(sell, tradePrice, executable);
            } catch (OrderNotFoundException e) {
                // DB 에 없는 유령 주문: 주문장에서 버림 (남겨 두면 매 틱 같은 실패로 이 쪽 매칭이 막힘)
                log.error("Dropping ghost order not found in DB. orderId={}", sell.orderId(), e);
                orderQueueRegistry.orderCancel(sell.orderId(), stockCode);
                continue;
            } catch (Exception e) {
                // 체결 트랜잭션 실패(롤백): 주문은 주문장 제자리에 그대로 두고 이번 틱 매칭 중단
                log.error("Sell trade execution failed. orderId={}", sell.orderId(), e);
                return executed;
            }

            if (tradeResult == null) {
                // DB 에서 이미 취소·체결 완료된 주문: 주문장에서 뺌
                log.info("skip canceled order.");
                orderQueueRegistry.orderCancel(sell.orderId(), stockCode);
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

            OrderDto buy = orderQueueRegistry.peekBuy(stockCode).orElse(null);

            // 대기 주문이 없거나 가장 비싼 매수도 체결가보다 싸면 종료 (주문장은 그대로)
            if (buy == null || buy.orderPrice() < tradePrice) return executed;

            int executable = Math.min(leftQuantity, buy.remainingQuantity());

            TradeResult tradeResult;
            try {
                tradeResult = tradeExecutionService.executeBuyTrade(buy, tradePrice, executable);
            } catch (OrderNotFoundException e) {
                // DB 에 없는 유령 주문: 주문장에서 버림
                log.error("Dropping ghost order not found in DB. orderId={}", buy.orderId(), e);
                orderQueueRegistry.orderCancel(buy.orderId(), stockCode);
                continue;
            } catch (Exception e) {
                // 체결 트랜잭션 실패(롤백): 주문은 주문장 제자리에 그대로 두고 이번 틱 매칭 중단
                log.error("Buy trade execution failed. orderId={}", buy.orderId(), e);
                return executed;
            }

            if (tradeResult == null) {
                log.info("skip canceled order.");
                orderQueueRegistry.orderCancel(buy.orderId(), stockCode);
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

    private void finalizeOrderAfterExecution(OrderDto order, int remainingQuantity) {

        // 전량 체결이면 주문장에서 빼고, 부분 체결이면 잔량만 고침(자리 유지)
        // 그 사이 취소되어 주문장에 없으면 되살리지 않음
        if (remainingQuantity > 0) {
            orderQueueRegistry.replaceIfPresent(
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
        } else {
            orderQueueRegistry.orderCancel(order.orderId(), order.stockCode());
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
