package arile.toy.stocksystem.bffserver.exception.user;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import org.springframework.http.HttpStatus;

/** 로그인 실패가 많아 잠시 잠김 (429) */
public class LoginLockedException extends ClientErrorException {

    public LoginLockedException() {
        super(HttpStatus.TOO_MANY_REQUESTS, "로그인에 5번 이상 실패해 10분 동안 로그인할 수 없습니다.");
    }
}
