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

    @Test
    @DisplayName("영업일(33)·거래정지(35)·시간 구분(43) 필드를 읽고, 없거나 형식이 다르면 '알 수 없음'")
    void parsesMeta() {
        String[] record = TickMessages.tradeRecord("005930", "70000", 1000);
        record[33] = "20261224";
        record[35] = "Y";
        record[43] = "C";

        TradePriceTickParser.TickMeta meta = TradePriceTickParser.parse(TickMessages.message("H0STCNT0", record)).get(0).meta();

        assertThat(meta.businessDate()).isEqualTo("20261224");
        assertThat(meta.tradingHalted()).isTrue();
        assertThat(meta.viActive()).isTrue();
        assertThat(meta.expectedPriceOnly()).isFalse();

        TradePriceTickParser.TickMeta defaults = TradePriceTickParser.parse(
                TickMessages.message("H0STCNT0", TickMessages.tradeRecord("005930", "70000", 1000))).get(0).meta();
        assertThat(defaults.businessDate()).isNull();   // "0" 은 날짜 형식이 아님
        assertThat(defaults.tradingHalted()).isFalse();
        assertThat(defaults.hourClassCode()).isEqualTo("0");

        assertThat(new TradePriceTickParser.TickMeta(null, false, "B").expectedPriceOnly()).isTrue();
    }

    @Test
    @DisplayName("장운영(34)·시장 구분(46)을 읽고, 장운영이 비어 있으면 보통 매매(20)로 본다")
    void parsesOperationCode() {
        String[] afterHours = TickMessages.tradeRecord("005930", "70000", 1000);
        afterHours[34] = "31";
        afterHours[46] = "5";
        String[] blank = TickMessages.tradeRecord("005930", "70000", 1000);
        blank[34] = "";

        TradePriceTickParser.TickMeta meta = TradePriceTickParser.parse(TickMessages.message("H0STCNT0", afterHours)).get(0).meta();
        TradePriceTickParser.TickMeta blankMeta = TradePriceTickParser.parse(TickMessages.message("H0STCNT0", blank)).get(0).meta();

        assertThat(meta.marketOperationCode()).isEqualTo("31");
        assertThat(meta.sessionCode()).isEqualTo("5");
        assertThat(meta.regularTrade()).isFalse();
        assertThat(blankMeta.regularTrade()).isTrue();
        assertThat(TradePriceTickParser.TickMeta.UNKNOWN.regularTrade()).isTrue();
    }

    @Test
    @DisplayName("레코드 크기 = 필드 수 ÷ 레코드 수 (한 건이면 필드 수 전체, 나눠떨어지지 않으면 기본 크기)")
    void recordSize() {
        assertThat(TradePriceTickParser.recordSize(47, 1, 46)).isEqualTo(47);
        assertThat(TradePriceTickParser.recordSize(94, 2, 46)).isEqualTo(47);
        assertThat(TradePriceTickParser.recordSize(95, 2, 46)).isEqualTo(46);
    }

    @Test
    @DisplayName("레코드 두 건을 각각 읽는다 (끝의 빈 필드도 개수에 넣음)")
    void parsesTwoRecords() {
        String[] a = TickMessages.tradeRecord("005930", "70000", 1000);
        String[] b = TickMessages.tradeRecord("000660", "120000", 1000);
        a[44] = "";
        b[44] = "";

        var ticks = TradePriceTickParser.parse(TickMessages.message("H0STCNT0", a, b));

        assertThat(ticks).hasSize(2);
        assertThat(ticks.get(1).trade().stockCode()).isEqualTo("000660");
        assertThat(ticks.get(1).meta().sessionCode()).isEqualTo("2");
    }
}
