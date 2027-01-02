package arile.toy.stocksystem.common.logging;

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

/**
 * 로그 메시지(%m)의 줄바꿈(CR·LF)을 \r·\n 두 글자로 바꿔 한 줄로 남긴다.
 * 아이디·종목 코드 같은 사용자 입력에 줄바꿈이 섞여도 가짜 로그 줄을 만들 수 없다 (로그 주입 방지).
 * 예외의 스택 트레이스는 메시지와 따로 출력되므로 여러 줄 그대로 남는다.
 * logback-spring.xml 에서 m·msg·message 변환어에 연결한다.
 */
public class CrlfEscapingMessageConverter extends MessageConverter {

    @Override
    public String convert(ILoggingEvent event) {
        return escape(super.convert(event));
    }

    static String escape(String message) {
        if (message == null || (message.indexOf('\r') < 0 && message.indexOf('\n') < 0)) {
            return message;
        }
        return message.replace("\r", "\\r").replace("\n", "\\n");
    }
}
