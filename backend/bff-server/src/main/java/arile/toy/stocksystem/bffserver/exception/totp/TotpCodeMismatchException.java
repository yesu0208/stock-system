package arile.toy.stocksystem.bffserver.exception.totp;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import org.springframework.http.HttpStatus;

/**
 * 2단계 인증 번호(또는 복구 코드)가 틀림 (400)
 * 로그인은 이미 된 상태에서 확인 값만 틀린 것이라 401 이 아님 (401 이면 화면이 토큰 재발급을 시도함)
 */
public class TotpCodeMismatchException extends ClientErrorException {

    public TotpCodeMismatchException() {
        super(HttpStatus.BAD_REQUEST, "인증 번호가 맞지 않습니다.");
    }
}
