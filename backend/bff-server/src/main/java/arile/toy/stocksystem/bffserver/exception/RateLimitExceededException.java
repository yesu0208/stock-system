package arile.toy.stocksystem.bffserver.exception;

import org.springframework.http.HttpStatus;

/** 요청이 너무 잦음 (429) */
public class RateLimitExceededException extends ClientErrorException {

    public RateLimitExceededException() {
        super(HttpStatus.TOO_MANY_REQUESTS, "요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.");
    }
}
