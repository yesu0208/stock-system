package arile.toy.stocksystem.common.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class CrlfEscapingMessageConverterTest {

    private final PrintStream originalOut = System.out;

    @AfterEach
    void restoreOut() {
        System.setOut(originalOut);
    }

    @Test
    @DisplayName("줄바꿈(CR·LF)을 \\r·\\n 두 글자로 바꾸고, 줄바꿈이 없으면 그대로 둔다")
    void escape() {
        assertThat(CrlfEscapingMessageConverter.escape("user1\r\nINFO fake line"))
                .isEqualTo("user1\\r\\nINFO fake line");
        assertThat(CrlfEscapingMessageConverter.escape("a\nb")).isEqualTo("a\\nb");
        assertThat(CrlfEscapingMessageConverter.escape("normal")).isEqualTo("normal");
        assertThat(CrlfEscapingMessageConverter.escape(null)).isNull();
    }

    @Test
    @DisplayName("logback-spring.xml 을 읽은 로거는 인자에 섞인 줄바꿈으로 새 로그 줄을 만들지 못한다")
    void logbackSpringXml_escapesInjectedLineBreaks() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));

        LoggerContext context = new LoggerContext();
        context.setMDCAdapter(new LogbackMDCAdapter());
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        URL config = getClass().getClassLoader().getResource("logback-spring.xml");
        assertThat(config).isNotNull();
        configurator.doConfigure(config);

        Logger logger = context.getLogger("injection-test");
        logger.info("login failed. username={}", "attacker\n2027-01-01T00:00:00 INFO forged admin login");
        context.stop();

        String printed = out.toString(StandardCharsets.UTF_8);
        assertThat(printed).contains("username=attacker\\n2027-01-01T00:00:00 INFO forged admin login");
        assertThat(printed.lines().filter(line -> line.contains("forged admin login"))).hasSize(1);
        assertThat(printed.lines().filter(line -> line.startsWith("2027-01-01T00:00:00"))).isEmpty();
    }
}
