package arile.toy.stocksystem.stockserver.exception;

/**
 * 메모리 큐에는 있는데 DB 에는 없는 주문 (커밋되지 않은 '유령 주문')
 * 매칭 루프는 이 예외면 주문을 큐에 다시 넣지 않고 버린다 (일시 오류와 구분).
 */
public class OrderNotFoundException extends IllegalArgumentException {   // '주문 없음'을 IllegalArgumentException 으로 잡던 곳과 호환
    public OrderNotFoundException(Long orderId) {
        super("Order not found. orderId=" + orderId);
    }
}
