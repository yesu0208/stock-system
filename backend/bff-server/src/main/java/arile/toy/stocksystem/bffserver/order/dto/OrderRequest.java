package arile.toy.stocksystem.bffserver.order.dto;

import arile.toy.stocksystem.bffserver.leverage.dto.LeverageRatio;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record OrderRequest(
        @NotEmpty String stockCode,
        @NotNull OrderType orderType,
        @NotNull @Positive Integer orderPrice,
        @NotNull @Positive Integer orderQuantity,
        LeverageRatio leverageRatio,
        OrderExecutionType orderExecutionType,
        // 화면이 주문마다 만드는 요청 ID (FIX ClOrdID). 같은 값으로 다시 와도 주문은 하나만 생김
        @Size(max = 64) @Pattern(regexp = "[A-Za-z0-9_-]+") String clientOrderId
) {
    /** 기존 호출 호환 (clientOrderId 없음 → BFF 가 만들어 붙임) */
    public OrderRequest(String stockCode, OrderType orderType, Integer orderPrice, Integer orderQuantity,
                        LeverageRatio leverageRatio, OrderExecutionType orderExecutionType) {
        this(stockCode, orderType, orderPrice, orderQuantity, leverageRatio, orderExecutionType, null);
    }

    /** clientOrderId 만 바꾼 사본 */
    public OrderRequest withClientOrderId(String clientOrderId) {
        return new OrderRequest(stockCode, orderType, orderPrice, orderQuantity,
                leverageRatio, orderExecutionType, clientOrderId);
    }

    /** leverageRatio가 null이면 spot으로 간주 */
    public LeverageRatio leverageRatioOrDefault() {
        return leverageRatio == null ? LeverageRatio.SPOT : leverageRatio;
    }

    /** orderExecutionType이 null이면 기존 클라이언트 호환을 위해 LIMIT으로 간주 */
    public OrderExecutionType orderExecutionTypeOrDefault() {
        return orderExecutionType == null ? OrderExecutionType.LIMIT : orderExecutionType;
    }
}
