package arile.toy.stocksystem.bffserver.order.controller;

import arile.toy.stocksystem.bffserver.exception.close.MarketClosedException;
import arile.toy.stocksystem.bffserver.exception.order.ClientOrderIdMismatchException;
import arile.toy.stocksystem.bffserver.leverage.service.LeverageAccessValidator;
import arile.toy.stocksystem.bffserver.market.phase.BffServerMarketPhaseRegistry;
import arile.toy.stocksystem.bffserver.order.dto.OrderRequest;
import arile.toy.stocksystem.bffserver.order.dto.OrderResponse;
import arile.toy.stocksystem.bffserver.order.service.OrderIngressService;
import arile.toy.stocksystem.bffserver.order.validation.PreTradeGuard;
import arile.toy.stocksystem.bffserver.security.idempotency.IdempotencyFilter;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("api/v1/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderIngressService orderIngressService;
    private final BffServerMarketPhaseRegistry bffServerMarketPhaseRegistry;
    private final LeverageAccessValidator leverageAccessValidator;
    private final PreTradeGuard preTradeGuard;   // 1차 점검 (호가 단위·수량·금액·개수)

    @PostMapping
    public ResponseEntity<OrderResponse> order(
            @Valid @RequestBody OrderRequest body,
            @RequestHeader(value = IdempotencyFilter.HEADER, required = false) String idempotencyKey,
            @AuthenticationPrincipal UserDetails user
    ) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        // 입력 오류라 장 상태·등급·1차 점검보다 먼저 확인
        OrderRequest orderRequest = withIdempotencyKey(body, idempotencyKey);

        String stockCode = orderRequest.stockCode();

        if (bffServerMarketPhaseRegistry.isClosed(stockCode)) {
            throw new MarketClosedException();
        }

        String username = user.getUsername();

        leverageAccessValidator.validate(username, orderRequest.leverageRatioOrDefault());

        // 1차 점검: 호가 단위·수량·금액·개수 (시장가도 화면이 보낸 상대편 최우선 호가 가격으로)
        preTradeGuard.checkOrder(username, orderRequest.orderPrice(), orderRequest.orderQuantity());

        OrderResponse orderResponse =
                orderIngressService.receive(username, orderRequest);

        return ResponseEntity.ok(orderResponse);
    }

    /**
     * Idempotency-Key 를 주문 요청 ID(clientOrderId)로도 씀 → 입구(필터)와 stock 의 중복 확인이 같은 번호
     *  - 헤더만 있으면 헤더 값, 둘 다 있으면 같아야 함 (다르면 400), 헤더가 없으면 본문 그대로
     *  - 헤더 형식(영문·숫자·'-'·'_' 8~64자)은 IdempotencyFilter 가 먼저 확인하므로 clientOrderId 형식에도 맞음
     */
    private static OrderRequest withIdempotencyKey(OrderRequest request, String idempotencyKey) {
        if (idempotencyKey == null) {
            return request;
        }
        if (request.clientOrderId() == null) {
            return request.withClientOrderId(idempotencyKey);
        }
        if (!request.clientOrderId().equals(idempotencyKey)) {
            throw new ClientOrderIdMismatchException();
        }
        return request;
    }
}
