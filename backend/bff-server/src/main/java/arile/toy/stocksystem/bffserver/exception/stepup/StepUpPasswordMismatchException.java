package arile.toy.stocksystem.bffserver.exception.stepup;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import org.springframework.http.HttpStatus;

/**
 * 추가 인증의 비밀번호가 틀림 (400)
 * 로그인은 이미 된 상태에서 확인 값만 틀린 것이라 401 이 아님 (401 이면 화면이 토큰 재발급을 시도함)
 */
public class StepUpPasswordMismatchException extends ClientErrorException {

    public StepUpPasswordMismatchException() {
        super(HttpStatus.BAD_REQUEST, "비밀번호가 맞지 않습니다.");
    }
}
