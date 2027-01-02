package arile.toy.stocksystem.bffserver.exception.totp;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import org.springframework.http.HttpStatus;

/** 2단계 인증 번호를 여러 번 틀려 잠시 잠김 (429), 문구의 줄바꿈은 화면에 그대로 보임 */
public class TotpLockedException extends ClientErrorException {

    public TotpLockedException() {
        super(HttpStatus.TOO_MANY_REQUESTS, "인증 번호를 5번 이상 틀려\n10분 동안 확인할 수 없습니다.");
    }
}
