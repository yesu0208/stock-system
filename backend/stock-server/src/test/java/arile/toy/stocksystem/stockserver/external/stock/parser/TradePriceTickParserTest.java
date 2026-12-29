package arile.toy.stocksystem.stockserver.external.stock.parser;

import arile.toy.stocksystem.stockserver.external.stock.TickMessages;
import arile.toy.stocksystem.stockserver.external.stock.message.StockSummaryTickMessage;
import arile.toy.stocksystem.stockserver.external.stock.parser.TradePriceTickParser.ParsedTradeTick;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 체결가 메시지 1회 파싱 */
@DisplayName("[Parser] 체결가 메시지 파싱 테스트")
class TradePriceTickParserTest {

    @Test
    @DisplayName("레코드마다 체결가 틱과 요약을 한 번에 만든다")
    void parsesTradeAndSummary() {
        List<ParsedTradeTick> ticks = TradePriceTickParser.parse(
                TickMessages.message("H0STCNT0", TickMessages.tradeRecord("005930", "70000", 1000)));

        assertThat(ticks).hasSize(1);
        ParsedTradeTick tick = ticks.get(0);
        assertThat(tick.stockCode()).isEqualTo("005930");
        assertThat(tick.trade().curPrice()).isEqualTo(70_000);
        assertThat(tick.trade().prevClosePrice()).isEqualTo(69_000);
        assertThat(tick.trade().prevCloseRate()).isEqualTo("1.45");
        assertThat(tick.summary()).isEqualTo(new StockSummaryTickMessage("005930", 70_000, 1000));
    }

    @Test
    @DisplayName("여러 건 중 현재가를 해석할 수 없는 레코드는 체결가·요약 모두 null, 나머지는 정상")
    void invalidPrice_bothNull() {
        List<ParsedTradeTick> ticks = TradePriceTickParser.parse(TickMessages.message("H0STCNT0",
                TickMessages.tradeRecord("005930", "70000.5", 1000),
                TickMessages.tradeRecord("000660", "120000", -500)));

        assertThat(ticks).extracting(ParsedTradeTick::stockCode).containsExactly("005930", "000660");
        assertThat(ticks.get(0).trade()).isNull();
        assertThat(ticks.get(0).summary()).isNull();
        assertThat(ticks.get(1).trade().stockCode()).isEqualTo("000660");
        assertThat(ticks.get(1).summary()).isEqualTo(new StockSummaryTickMessage("000660", 120_000, -500));
    }

    @Test
    @DisplayName("체결가 틱에만 쓰는 필드가 깨지면 체결가만 null, 요약은 그대로")
    void invalidTradeOnlyField_summaryKept() {
        String[] record = TickMessages.tradeRecord("005930", "70000", -300);
        record[7] = "x";

        ParsedTradeTick tick = TradePriceTickParser.parse(TickMessages.message("H0STCNT0", record)).get(0);

        assertThat(tick.trade()).isNull();
        assertThat(tick.summary()).isEqualTo(new StockSummaryTickMessage("005930", 70_000, -300));
    }
}
