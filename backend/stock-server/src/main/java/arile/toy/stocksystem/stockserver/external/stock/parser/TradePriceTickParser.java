package arile.toy.stocksystem.stockserver.external.stock.parser;

import arile.toy.stocksystem.stockserver.external.stock.message.StockSummaryTickMessage;
import arile.toy.stocksystem.stockserver.external.stock.message.TickMessageType;
import arile.toy.stocksystem.stockserver.external.stock.message.TradePriceTickMessage;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;

/**
 * 체결가(H0STCNT0) 메시지를 한 번만 파싱
 *
 * 체결가 처리(TradePriceTickMessageHandler)와 요약 처리(StockSummaryTickMessageHandler)가 같은 파싱 결과를 나눠 씀
 * 레코드마다 체결가 틱·요약을 따로 만들어, 한쪽 필드만 깨져도 다른 쪽은 그대로 처리
 */
@Slf4j
public final class TradePriceTickParser {

    static final int FIELD_SIZE = 47;

    private TradePriceTickParser() {
    }

    /**
     * @param stockCode 종목 코드
     * @param trade     체결가 틱 (필드를 해석할 수 없으면 null)
     * @param summary   요약 (현재가·전일 대비를 해석할 수 없으면 null)
     */
    public record ParsedTradeTick(String stockCode, TradePriceTickMessage trade, StockSummaryTickMessage summary) {
    }

    public static List<ParsedTradeTick> parse(String message) {
        String[] parts = message.split("\\|", 4);

//      String encrypted = parts[0];
        int count = Integer.parseInt(parts[2]); // 한 메시지에 여러 개의 데이터 들어있을 수 있다
        String payload = parts[3];

//      복호화(생략)
//      if ("1".equals(encrypted)) {
//          payload = aes256.decrypt(payload, key, iv);
//      }

        String[] fields = payload.split("\\^");
        List<ParsedTradeTick> ticks = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            int offset = i * FIELD_SIZE;
            String stockCode = fields[offset];
            ticks.add(new ParsedTradeTick(stockCode, trade(fields, offset, stockCode), summary(fields, offset, stockCode)));
        }
        return ticks;
    }

    private static TradePriceTickMessage trade(String[] fields, int offset, String stockCode) {
        try {
            Integer curPrice = Integer.parseInt(fields[offset + 2]);
            Integer prevCloseDiff = Integer.parseInt(fields[offset + 4]);
            Integer prevClosePrice = curPrice - prevCloseDiff;
            String prevCloseRate = (prevClosePrice != 0)
                    ? String.format("%.2f", (prevCloseDiff * 100.0) / prevClosePrice)
                    : "0.00";

            return new TradePriceTickMessage(
                    TickMessageType.TRADEPRICE,
                    stockCode,
                    fields[offset + 1],
                    curPrice,
                    prevCloseDiff,
                    prevClosePrice,
                    prevCloseRate,
                    Integer.parseInt(fields[offset + 7]),
                    Integer.parseInt(fields[offset + 8]),
                    Integer.parseInt(fields[offset + 9]),
                    Integer.parseInt(fields[offset + 12]),
                    Integer.parseInt(fields[offset + 13]),
                    Long.parseLong(fields[offset + 14]),
                    Integer.parseInt(fields[offset + 19]),
                    Integer.parseInt(fields[offset + 20]),
                    fields[offset + 21],
                    Integer.parseInt(fields[offset + 41])
            );
        } catch (NumberFormatException e) {
            log.warn("[TICK 파싱 실패] 소수점 등 처리 불가 가격 데이터 무시. stockCode={}, message={}",
                    stockCode, e.getMessage());
            return null;
        }
    }

    private static StockSummaryTickMessage summary(String[] fields, int offset, String stockCode) {
        try {
            return new StockSummaryTickMessage(
                    stockCode,
                    Integer.parseInt(fields[offset + 2]),
                    Integer.parseInt(fields[offset + 4])
            );
        } catch (NumberFormatException e) {
            log.warn("[SUMMARY 파싱 실패] 처리 불가 데이터 무시. stockCode={}, message={}",
                    stockCode, e.getMessage());
            return null;
        }
    }
}
