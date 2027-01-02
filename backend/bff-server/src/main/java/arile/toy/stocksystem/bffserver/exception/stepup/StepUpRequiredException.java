package arile.toy.stocksystem.bffserver.exception.stepup;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import org.springframework.http.HttpStatus;

/**
 * 추가 인증 필요 (428 Precondition Required)
 * 위험한 작업에 X-Step-Up-Token 이 없거나 만료·남의 토큰이면 던짐 → 화면이 본인 확인 창을 띄운 뒤 같은 요청을 다시 보냄
 */
public class StepUpRequiredException extends ClientErrorException {

    public StepUpRequiredException() {
        super(HttpStatus.PRECONDITION_REQUIRED, "본인 확인이 필요합니다.");
    }
}
