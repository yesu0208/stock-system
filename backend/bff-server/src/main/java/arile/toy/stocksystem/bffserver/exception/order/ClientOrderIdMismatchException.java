package arile.toy.stocksystem.bffserver.exception.order;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import org.springframework.http.HttpStatus;

/**
 * 본문의 주문 요청 ID(clientOrderId)와 Idempotency-Key 헤더가 다름 (400)
 * 어느 값으로 중복을 막을지 정할 수 없어 주문을 보내지 않음
 */
public class ClientOrderIdMismatchException extends ClientErrorException {

    public ClientOrderIdMismatchException() {
        super(HttpStatus.BAD_REQUEST, "주문 요청 ID 와 Idempotency-Key 가 다릅니다.");
    }
}
