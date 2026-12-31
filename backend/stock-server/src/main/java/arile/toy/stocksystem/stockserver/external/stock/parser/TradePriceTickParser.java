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
 * 레코드 크기는 필드 수 ÷ 레코드 수 (KIS 가 필드를 늘려도 두 번째 레코드부터 위치가 어긋나지 않게)
 */
@Slf4j
public final class TradePriceTickParser {

    /** 필드 수가 레코드 수로 나눠떨어지지 않을 때 쓰는 기본 레코드 크기 */
    static final int FIELD_SIZE = 47;

    private TradePriceTickParser() {
    }

    /**
     * @param stockCode 종목 코드
     * @param trade     체결가 틱 (필드를 해석할 수 없으면 null)
     * @param summary   요약 (현재가·전일 대비를 해석할 수 없으면 null)
     * @param meta      영업일·거래정지·시간 구분 (Redis 로 저장·발행하는 틱 형식은 그대로 두려고 따로 둠)
     */
    public record ParsedTradeTick(String stockCode, TradePriceTickMessage trade, StockSummaryTickMessage summary,
                                  TickMeta meta) {

        /** 기존 호출부 호환 (meta 없음) */
        public ParsedTradeTick(String stockCode, TradePriceTickMessage trade, StockSummaryTickMessage summary) {
            this(stockCode, trade, summary, TickMeta.UNKNOWN);
        }
    }

    /**
     * KIS H0STCNT0 의 뒤쪽 필드
     * @param businessDate        BSOP_DATE (영업일자 yyyyMMdd, 없거나 형식이 다르면 null)
     * @param tradingHalted       TRHT_YN (거래정지 여부 'Y')
     * @param hourClassCode       HOUR_CLS_CODE (0: 장중, A: 장후예상, B: 장전예상, C: 9시 이후 예상가·VI 발동, D: 시간외 단일가 예상)
     * @param marketOperationCode NEW_MKOP_CLS_CODE (20: 정규장·애프터마켓 보통 매매, 31: 장후 시간외 종가 등)
     * @param sessionCode         마지막 필드 (문서에 이름 없음, 관찰값: 정규장 2·시간외 종가 5·애프터마켓 3 — 로그용)
     */
    public record TickMeta(String businessDate, boolean tradingHalted, String hourClassCode,
                           String marketOperationCode, String sessionCode) {

        /** 뒤쪽 필드가 없는 메시지(테스트·부하 테스트용 가짜 틱)는 정규장 보통 매매로 봄 */
        public static final TickMeta UNKNOWN = new TickMeta(null, false, "0", "20", null);

        public TickMeta(String businessDate, boolean tradingHalted, String hourClassCode) {
            this(businessDate, tradingHalted, hourClassCode, "20", null);
        }

        /** 정규장·애프터마켓의 보통 매매 (시간외 종가 등 우리가 다루지 않는 매매가 아님) */
        public boolean regularTrade() {
            return "20".equals(marketOperationCode);
        }

        /** VI 발동(단일가) 중 표시 */
        public boolean viActive() {
            return "C".equals(hourClassCode);
        }

        /** 예상 체결가(실제 체결 아님) 표시: A·B·D (C 는 VI 표시로 따로 판단) */
        public boolean expectedPriceOnly() {
            return "A".equals(hourClassCode) || "B".equals(hourClassCode) || "D".equals(hourClassCode);
        }
    }

    static final int BSOP_DATE = 33;
    static final int NEW_MKOP_CLS_CODE = 34;
    static final int TRHT_YN = 35;
    static final int HOUR_CLS_CODE = 43;
    static final int SESSION_CODE = 46;

    public static List<ParsedTradeTick> parse(String message) {
        String[] parts = message.split("\\|", 4);

//      String encrypted = parts[0];
        int count = Integer.parseInt(parts[2]); // 한 메시지에 여러 개의 데이터 들어있을 수 있다
        String payload = parts[3];

//      복호화(생략)
//      if ("1".equals(encrypted)) {
//          payload = aes256.decrypt(payload, key, iv);
//      }

        String[] fields = payload.split("\\^", -1);
        int recordSize = recordSize(fields.length, count, FIELD_SIZE);
        List<ParsedTradeTick> ticks = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            int offset = i * recordSize;
            if (offset >= fields.length) {
                break;
            }
            String stockCode = fields[offset];
            ticks.add(new ParsedTradeTick(stockCode, trade(fields, offset, stockCode), summary(fields, offset, stockCode),
                    meta(fields, offset)));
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

    /**
     * 한 레코드의 필드 수: 전체 필드 수가 레코드 수로 나눠떨어지면 그 몫, 아니면 기본 크기
     * (레코드 1건이면 그 메시지의 필드 수 전체)
     */
    public static int recordSize(int fieldCount, int recordCount, int defaultSize) {
        if (recordCount <= 1) {
            return Math.max(fieldCount, 1);
        }
        return fieldCount % recordCount == 0 ? fieldCount / recordCount : defaultSize;
    }

    /** 뒤쪽 필드가 없거나(테스트·가짜 틱 메시지) 형식이 다르면 '알 수 없음'(정규장 보통 매매)으로 */
    static TickMeta meta(String[] fields, int offset) {
        String date = field(fields, offset + BSOP_DATE);
        String halted = field(fields, offset + TRHT_YN);
        String hourClass = field(fields, offset + HOUR_CLS_CODE);
        String operation = field(fields, offset + NEW_MKOP_CLS_CODE);
        String session = field(fields, offset + SESSION_CODE);
        return new TickMeta(
                date != null && date.matches("\\d{8}") ? date : null,
                "Y".equalsIgnoreCase(halted),
                hourClass == null || hourClass.isBlank() ? "0" : hourClass.trim(),
                operation == null || operation.isBlank() ? "20" : operation.trim(),
                session == null || session.isBlank() ? null : session.trim());
    }

    private static String field(String[] fields, int index) {
        return index < fields.length ? fields[index] : null;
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
