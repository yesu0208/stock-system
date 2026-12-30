package arile.toy.stocksystem.stockserver.order.service;

import arile.toy.stocksystem.stockserver.order.dto.*;
import arile.toy.stocksystem.stockserver.order.entity.OrderEntity;
import arile.toy.stocksystem.stockserver.order.event.StockServerOrderRequestEvent;
import arile.toy.stocksystem.stockserver.order.event.publisher.OrderResponseEventPublisher;
import arile.toy.stocksystem.stockserver.order.repository.OrderRepository;
import arile.toy.stocksystem.stockserver.order.repository.StockServerOrderResponseRepository;
import arile.toy.stocksystem.stockserver.useraccount.client.AccountApiClient;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandRecorder;
import arile.toy.stocksystem.stockserver.order.validation.PreTradeCheckService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Service
@RequiredArgsConstructor
@Slf4j
public class OrderService {

    private final OrderRepository orderRepository;
    private final OrderQueueRegistry orderQueueRegistry;
    private final OrderResponseEventPublisher orderResponseEventPublisher;
    private final StockServerOrderResponseRepository stockServerOrderResponseRepository;
    private final AccountApiClient accountApiClient;
    private final QueuePositionBroadcastService queuePositionBroadcastService;
    private final ReserveAmountCalculator reserveAmountCalculator;
    private final AccountCommandRecorder accountCommandRecorder;   // 등록 실패 시 예약 무효화
    private final PreTradeCheckService preTradeCheckService;   // 주문 사전 점검

    private MeterRegistry meterRegistry = Metrics.globalRegistry;

    @Autowired
    public void setMeterRegistry(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public OrderEntity registerOrder(StockServerOrderRequestEvent request, boolean fromAutoOrder) {

        // 같은 사용자 요청(clientOrderId)이 이미 주문이 됐으면 새로 만들지 않음
        // (네트워크 재전송·스트림 재처리로 같은 요청이 다시 와도 주문·예약은 하나만)
        Optional<OrderEntity> existing = findExisting(request);
        if (existing.isPresent()) {
            return replyExisting(existing.get());
        }

        // 사용자 주문 사전 점검: 거래 차단·애프터마켓 시장가·수량/금액 상한·호가 단위·가격제한폭
        // 시장가는 가격을 매수=상한가·매도=하한가로 정해 예약 (실제 체결가와의 차액은 체결 때 환급)
        // 자동주문·트레일링·OTOCO 로 발동된 주문은 각자 등록할 때 점검을 마쳤고 가격도 서버가 정하므로 제외
        if (request.origin() == OrderOrigin.MANUAL) {
            PreTradeCheckService.Result check = preTradeCheckService.check(request.stockCode(), request.orderType(),
                    request.orderExecutionType(), request.orderPrice(), request.orderQuantity());
            if (!check.passed()) {
                publishRejection(request, check.errorCode());
                return null;
            }
            if (!Objects.equals(check.orderPrice(), request.orderPrice())) {
                request = request.withOrderPrice(check.orderPrice());
            }
        }

        // 예약 요청 ID: 같은 주문 요청이면 같은 ID → account-server 가 한 번만 예약
        String reserveRequestId = resolveReserveRequestId(request);
        Instant reservedAt = Instant.now();   // 무효화 시 정산 전후 판단용 (예약 직전 시각)

        long orderAmount = (long) request.orderPrice() * request.orderQuantity();
        LeverageRatio leverageRatio = request.leverageRatio() == null ? LeverageRatio.SPOT : request.leverageRatio();

        // 레버리지 매수 시 실제 예약해야 할 현금은 "매수금액 전체"가 아니라 "개시증거금"만큼
        long reserveAmount = resolveReserveAmount(request.orderType(), leverageRatio, orderAmount);

        // 매수 주문에 한해, 예약 시점에 수수료를 한 번만 계산해 저장
        // 부분체결/취소마다 이 값을 재계산 없이 정확히 소진(consumeReservedFee)하기 위함
        Long initialReservedFee = request.orderType() == OrderType.BUY
                ? reserveAmountCalculator.calculateFee(orderAmount)
                : null;

        // 레버리지 매수 주문에 한해, 예약 시점에 개시증거금(margin)을 한 번만 계산해 저장
        // fee와 동일한 이유(calculateMarginDeposit의 반올림)로 재계산 대신 소진 방식을 쓰기 위함.
        // 현금(SPOT) 주문은 증거금 개념이 없어 null 유지.
        Long initialReservedMargin = request.orderType() == OrderType.BUY && !leverageRatio.isSpot()
                ? leverageRatio.calculateMarginDeposit(orderAmount)
                : null;

        if (!fromAutoOrder && request.orderType() == OrderType.BUY) {
            boolean reserved = accountApiClient
                    .reserveCash(request.username(), reserveAmount, reserveRequestId);
            if (!reserved) {
                publishRejection(request, OrderErrorCode.INSUFFICIENT_BALANCE);
                return null;
            }
        } else if (!fromAutoOrder) {
            // 레버리지 매도는 현물 재고가 아니라 레버리지 포지션 수량을 검증해야 하므로 별도 분기
            boolean reserved = accountApiClient.reserveStock(
                    request.username(), request.stockCode(), leverageRatio, request.orderQuantity(), reserveRequestId);

            if (!reserved) {
                publishRejection(request, OrderErrorCode.INSUFFICIENT_STOCK);
                return null;
            }
        }

        OrderEntity savedOrder = null;

        try {
            OrderEntity orderEntity = OrderEntity.of(
                    request.username(),
                    request.stockCode(),
                    request.orderType(),
                    leverageRatio,
                    request.orderPrice(),
                    request.orderQuantity(),
                    OrderStatus.OPEN,
                    request.orderQuantity(),
                    request.orderExecutionType(),
                    request.origin(),
                    request.originId(),
                    initialReservedFee,
                    initialReservedMargin
            );
            orderEntity.setClientOrderId(request.clientOrderId());
            Timer.Sample saveSample = Timer.start(meterRegistry);
            savedOrder = orderRepository.save(orderEntity);
            saveSample.stop(stepTimer("save"));

            // 바깥 트랜잭션 안(OTOCO 진입·청산)에서 불렸다면, 커밋된 뒤에 메모리 큐에 넣음
            // 커밋 전에 큐에 넣으면, 커밋이 실패했을 때 DB 에 없는 '유령 주문'이 큐에 남는다
            //       → 매 틱 "Order not found" 로 체결 실패 → 다시 큐에 넣기를 반복해 같은 쪽 매칭이 계속 막힘
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                registerAfterCommit(savedOrder, request, fromAutoOrder, leverageRatio, reserveAmount, reserveRequestId,
                        reservedAt);
                return savedOrder;
            }

            enqueue(savedOrder);

        } catch (DataIntegrityViolationException e) {
            // 같은 clientOrderId 가 동시에 처리돼 먼저 저장된 주문이 있음:
            // 예약은 같은 requestId 라 한 번만 잡혔으므로 되돌리지 않고(되돌리면 먼저 저장된 주문의 예약이 풀림) 기존 주문으로 응답
            Optional<OrderEntity> duplicated = findExisting(request);
            if (savedOrder == null && duplicated.isPresent()) {
                log.warn("Duplicate clientOrderId. Using existing order. username={}, clientOrderId={}",
                        request.username(), request.clientOrderId());
                return replyExisting(duplicated.get());
            }
            compensateFailedRegistration(request, fromAutoOrder, leverageRatio, reserveAmount, reserveRequestId,
                    reservedAt, savedOrder, e);
            throw e;
        } catch (Exception e) {
            // 저장 이후 단계(대기열 등록·브로드캐스트)에서 실패한 경우,
            // 예약분만 환불하고 주문을 OPEN으로 남겨 두면 재시작 시 워밍업으로 예약금 없는 주문이 대기열에 복구될 수 있음
            // -> 대기열에서 제거하고 CANCELED로 저장해 무효화
            if (savedOrder != null) {
                try {
                    orderQueueRegistry.orderCancel(savedOrder.getOrderId(), savedOrder.getStockCode());
                    savedOrder.changeOrderStatus(OrderStatus.CANCELED);
                    orderRepository.save(savedOrder);
                } catch (Exception cancelException) {
                    e.addSuppressed(cancelException);
                }
            }

            if (!fromAutoOrder) {
                refundReservation(request, leverageRatio, reserveAmount, reserveRequestId, reservedAt);
            }
            orderResponseEventPublisher.publishError(request, OrderErrorCode.INTERNAL_ERROR);
            throw e;
        }

        publishRegistered(savedOrder);

        return savedOrder;
    }

    // 저장된 주문을 메모리 큐에 넣고 대기 순번을 알림
    private void enqueue(OrderEntity savedOrder) {
        var orderDto = OrderDto.fromEntity(savedOrder);
        Timer.Sample enqueueSample = Timer.start(meterRegistry);
        orderQueueRegistry.orderEnqueue(orderDto);
        enqueueSample.stop(stepTimer("enqueue"));
        queuePositionBroadcastService.broadcastFrom(orderDto.stockCode(), orderDto.orderType(), orderDto.orderId());
    }

    /**
     * 바깥 트랜잭션이 커밋된 뒤 큐 등록·응답 발행, 롤백되면 이 주문을 위해 잡은 예약만 되돌림.
     * (OTOCO 청산 주문은 여기서 주식을 예약하므로 롤백 시 환불 필요. 진입 주문은 OTOCO 등록 때 예약해 두었으므로 환불하지 않음)
     */
    private void registerAfterCommit(OrderEntity savedOrder, StockServerOrderRequestEvent request,
                                     boolean fromAutoOrder, LeverageRatio leverageRatio, long reserveAmount,
                                     String reserveRequestId, Instant reservedAt) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    enqueue(savedOrder);
                } catch (Exception e) {
                    // 커밋은 끝났으므로 되돌릴 수 없음: 다음 기동 시 warmup 이 DB 에서 다시 큐에 올림
                    log.error("Order committed but enqueue failed. orderId={}", savedOrder.getOrderId(), e);
                }
                publishRegistered(savedOrder);
            }

            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK && !fromAutoOrder) {
                    log.warn("Outer transaction rolled back after order registration. Refunding reservation. orderId={}",
                            savedOrder.getOrderId());
                    refundReservation(request, leverageRatio, reserveAmount, reserveRequestId, reservedAt);
                }
            }
        });
    }

    /**
     * 등록 실패·바깥 트랜잭션 롤백 시 이 주문을 위해 잡은 예약을 되돌림.
     * 환불이 아니라 '무효화'로 기록: 예약됐으면 되돌리고, 같은 requestId 로 다시 예약을 요청해도 실패하게 고정
     * (환불만 하면 스트림 재처리 때 같은 requestId 예약이 '이미 예약됨'으로 응답돼 예약 없는 주문이 생길 수 있음).
     * 별도 트랜잭션으로 바로 커밋되므로 바깥 트랜잭션 롤백·완료 콜백 안에서도 안전하다.
     */
    private void refundReservation(StockServerOrderRequestEvent request, LeverageRatio leverageRatio, long reserveAmount,
                                   String reserveRequestId, Instant reservedAt) {
        if (request.orderType() == OrderType.BUY) {
            accountCommandRecorder.recordVoidCash(reserveRequestId, request.username(), reserveAmount, reservedAt);
        } else {
            accountCommandRecorder.recordVoidStock(reserveRequestId, request.username(), request.stockCode(),
                    leverageRatio, request.orderQuantity(), reservedAt);
        }
    }

    // 중복 저장 충돌 이외의 이유로 저장에 실패한 경우의 정리 (일반 예외 경로와 같음)
    private void compensateFailedRegistration(StockServerOrderRequestEvent request, boolean fromAutoOrder,
                                              LeverageRatio leverageRatio, long reserveAmount, String reserveRequestId,
                                              Instant reservedAt, OrderEntity savedOrder, Exception e) {
        if (savedOrder != null) {
            try {
                orderQueueRegistry.orderCancel(savedOrder.getOrderId(), savedOrder.getStockCode());
                savedOrder.changeOrderStatus(OrderStatus.CANCELED);
                orderRepository.save(savedOrder);
            } catch (Exception cancelException) {
                e.addSuppressed(cancelException);
            }
        }
        if (!fromAutoOrder) {
            refundReservation(request, leverageRatio, reserveAmount, reserveRequestId, reservedAt);
        }
        orderResponseEventPublisher.publishError(request, OrderErrorCode.INTERNAL_ERROR);
    }

    /**
     * 예약 거절 알림. OTOCO 청산 주문은 OTOCO 쪽이 재시도 후 결과를 따로 알리므로
     * 여기서 알리지 않음 (재시도마다 사용자에게 오류 알림이 반복되지 않게)
     */
    private void publishRejection(StockServerOrderRequestEvent request, OrderErrorCode errorCode) {
        if (request.origin() == OrderOrigin.OTOCO_TAKE_PROFIT || request.origin() == OrderOrigin.OTOCO_STOP_LOSS) {
            return;
        }
        orderResponseEventPublisher.publishError(request, errorCode);
    }

    private Optional<OrderEntity> findExisting(StockServerOrderRequestEvent request) {
        if (request.clientOrderId() == null) {
            return Optional.empty();
        }
        return orderRepository.findByUsernameAndClientOrderId(request.username(), request.clientOrderId());
    }

    // 이미 처리된 요청: 살아 있는 주문이면 등록 응답을 다시 보냄 (멱등 응답)
    private OrderEntity replyExisting(OrderEntity existing) {
        log.info("Order request already processed. orderId={}, clientOrderId={}, status={}",
                existing.getOrderId(), existing.getClientOrderId(), existing.getOrderStatus());
        if (existing.getOrderStatus().isOpen()) {
            publishRegistered(existing);
        }
        return existing;
    }

    /**
     * 예약 요청 ID
     * - 사용자 주문: clientOrderId 기준 → 같은 요청은 몇 번을 처리해도 같은 예약
     * - 그 밖(OTOCO 청산 등): 시도마다 새 ID. account-server 는 같은 ID 의 '거절'도 기억하므로,
     *   OTOCO 청산 재시도처럼 잠시 뒤 다시 시도하는 경우 같은 ID 를 쓰면 처음 거절이 계속 돌아옴
     *   (이번 호출 안의 전송 재시도는 같은 ID 라 멱등)
     */
    private String resolveReserveRequestId(StockServerOrderRequestEvent request) {
        if (request.clientOrderId() != null) {
            return "order-reserve:" + request.username() + ":" + request.clientOrderId();
        }
        return AccountApiClient.newRequestId("order-reserve");
    }

    // 응답 캐시 저장·발행을 메서드로 분리 (즉시 또는 커밋 뒤에 호출)
    private void publishRegistered(OrderEntity savedOrder) {
        var orderResponseMessage = StockServerOrderResponseMessage.of(savedOrder.getOrderId(),
                savedOrder.getUsername(), savedOrder.getStockCode(),
                savedOrder.getOrderType(), savedOrder.getLeverageRatio(), savedOrder.getOrderPrice(),
                savedOrder.getOrderQuantity(), savedOrder.getRemainingQuantity(),
                savedOrder.getOrderTime(), savedOrder.getOrderExecutionType(),
                savedOrder.getOrigin(), savedOrder.getOriginId());

        // 등록은 이미 완료됨: 응답 캐시 저장 실패가 예외로 전파되면 컨슈머 재시도로 예약·주문이 중복되므로 로그만 남김
        Timer.Sample responseSaveSample = Timer.start(meterRegistry);
        try {
            stockServerOrderResponseRepository.save(orderResponseMessage);
        } catch (Exception e) {
            log.warn("Order response save failed after registration. orderId={}", savedOrder.getOrderId(), e);
        }
        responseSaveSample.stop(stepTimer("response_save"));

        Timer.Sample publishSample = Timer.start(meterRegistry);
        orderResponseEventPublisher.publish(orderResponseMessage);
        publishSample.stop(stepTimer("publish"));
    }

    private Timer stepTimer(String step) {
        return Timer.builder("order.register.step")
                .tag("step", step)
                .publishPercentileHistogram()
                .register(meterRegistry);
    }

    private long resolveReserveAmount(OrderType orderType, LeverageRatio leverageRatio, long orderAmount) {
        if (orderType != OrderType.BUY) {
            return orderAmount;
        }
        return reserveAmountCalculator.calculateReserveAmount(leverageRatio, orderAmount);
    }

    /** 시스템 강제 취소(장 마감 정리, OTOCO 연동 등)용. 소유자 검증 없이 취소 상태로 변경. */
    @Transactional
    public UpdateOrderStatusResult updateOrderStatusByCancelEvent(Long orderId) {

        OrderEntity orderEntity = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new IllegalArgumentException("order not found"));

        return markCanceled(orderEntity);
    }

    /**
     * 사용자 취소 요청용.
     * 요청자가 주문 소유자이고 요청 종목코드가 주문 종목코드와 같을 때만 취소 상태로 변경한.
     * 불일치 시 상태를 변경하지 않고 empty를 반환 (타인 주문 취소, 다른 샤드로의 취소 라우팅 방지)
     */
    @Transactional
    public Optional<UpdateOrderStatusResult> updateOrderStatusByUserCancel(
            Long orderId, String username, String stockCode) {

        OrderEntity orderEntity = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new IllegalArgumentException("order not found"));

        if (username == null
                || !username.equals(orderEntity.getUsername())
                || !orderEntity.getStockCode().equals(stockCode)) {
            return Optional.empty();
        }

        return Optional.of(markCanceled(orderEntity));
    }

    private UpdateOrderStatusResult markCanceled(OrderEntity orderEntity) {

        OrderStatus prevStatus = orderEntity.getOrderStatus();

        if (prevStatus == OrderStatus.CANCELED ||
                prevStatus == OrderStatus.FILLED) {
            return UpdateOrderStatusResult.of(orderEntity, prevStatus);
        }

        orderEntity.changeOrderStatus(OrderStatus.CANCELED);
        return UpdateOrderStatusResult.of(orderEntity, prevStatus);
    }

    @Transactional
    public List<OrderEntity> findAllUnfilledOrders(List<String> stockCodes) {
        return orderRepository.findAllUnfilled(stockCodes);
    }

    /** warmup 용: 오늘 접수분만 */
    @Transactional(readOnly = true)
    public List<OrderEntity> findAllUnfilledOrdersSince(List<String> stockCodes, Instant since) {
        return orderRepository.findAllUnfilledSince(stockCodes, since);
    }

    /** 장 전 정리 용: 전날까지 접수돼 남은 것 */
    @Transactional(readOnly = true)
    public List<OrderEntity> findAllUnfilledOrdersBefore(List<String> stockCodes, Instant before) {
        return orderRepository.findAllUnfilledBefore(stockCodes, before);
    }
}
