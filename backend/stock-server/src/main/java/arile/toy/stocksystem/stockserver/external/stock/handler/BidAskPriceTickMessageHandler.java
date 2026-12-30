package arile.toy.stocksystem.stockserver.external.stock.handler;

import arile.toy.stocksystem.stockserver.external.stock.event.BidAskPriceTickEvent;
import arile.toy.stocksystem.stockserver.external.stock.event.PriceLevel;
import arile.toy.stocksystem.stockserver.external.stock.event.publisher.RedisBidAskPriceEventPublisher;
import arile.toy.stocksystem.stockserver.external.stock.executor.StockTickExecutor;
import arile.toy.stocksystem.stockserver.external.stock.message.BidAskPriceTickMessage;
import arile.toy.stocksystem.stockserver.external.stock.message.TickMessageType;
import arile.toy.stocksystem.stockserver.external.stock.parser.TradePriceTickParser;
import arile.toy.stocksystem.stockserver.external.stock.repository.StockServerRedisBidAskPriceRepository;
import arile.toy.stocksystem.stockserver.market.state.StockTradingState;
import arile.toy.stocksystem.stockserver.trade.quote.QuoteBook;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
@Slf4j
public class BidAskPriceTickMessageHandler {

    private final RedisBidAskPriceEventPublisher redisBidAskPriceEventPublisher;
    private final StockServerRedisBidAskPriceRepository stockServerBidAskPriceRepository;
    private final QuoteBook quoteBook;   // 등록 즉시 체결·대기 물량 계산용 최신 호가
    private final StockTradingState stockTradingState;   // 호가 시간 구분(동시호가·VI)·기준가
    private final StockTickExecutor stockTickExecutor;   // 체결 틱과 같은 레인에서 순서대로 반영

    /** 필드 수가 레코드 수로 나눠떨어지지 않을 때 쓰는 기본 레코드 크기 */
    static final int RECORD_SIZE = 63;
    static final int HOUR_CLS_CODE = 2;
    static final int ANTC_CNPR = 47;         // 예상 체결가
    static final int ANTC_CNTG_VRSS = 50;    // 예상 체결 전일 대비 (예상 체결가가 0 이면 −기준가)

    public void handle(String message) {

        String[] parts = message.split("\\|", 4);

//      String encrypted = parts[0];
        String trId = parts[1];
        int count = Integer.parseInt(parts[2]); // 한 메시지에 여러 개의 데이터 들어있을 수 있다
        String payload = parts[3];

//      복호화(생략)
//      if ("1".equals(encrypted)) {
//          payload = aes256.decrypt(payload, key, iv);
//      }

        String[] fields = payload.split("\\^", -1);
        // 레코드 크기는 필드 수 ÷ 레코드 수 (실제 H0STASP0 는 레코드당 63개)
        int fieldSize = TradePriceTickParser.recordSize(fields.length, count, RECORD_SIZE);
        int offset;

        for (int i = 0; i < count; i++) {
            offset = i * fieldSize;

            String stockCode = fields[offset];

            // 체결가·요약 핸들러와 동일하게, 파싱할 수 없는 레코드는 건너뛰고 다음 레코드를 처리
            try {
                BidAskPriceTickMessage bidAskPriceTickMessage = new BidAskPriceTickMessage(
                        TickMessageType.BIDASKPRICE,
                        stockCode,
                        List.of(new PriceLevel(Integer.parseInt(fields[offset + 3]), Integer.parseInt(fields[offset+23])),
                                new PriceLevel(Integer.parseInt(fields[offset + 4]), Integer.parseInt(fields[offset+24])),
                                new PriceLevel(Integer.parseInt(fields[offset + 5]), Integer.parseInt(fields[offset+25])),
                                new PriceLevel(Integer.parseInt(fields[offset + 6]), Integer.parseInt(fields[offset+26])),
                                new PriceLevel(Integer.parseInt(fields[offset + 7]), Integer.parseInt(fields[offset+27])),
                                new PriceLevel(Integer.parseInt(fields[offset + 8]), Integer.parseInt(fields[offset+28])),
                                new PriceLevel(Integer.parseInt(fields[offset + 9]), Integer.parseInt(fields[offset+29])),
                                new PriceLevel(Integer.parseInt(fields[offset + 10]), Integer.parseInt(fields[offset+30])),
                                new PriceLevel(Integer.parseInt(fields[offset + 11]), Integer.parseInt(fields[offset+31])),
                                new PriceLevel(Integer.parseInt(fields[offset + 12]), Integer.parseInt(fields[offset+32]))),
                        List.of(new PriceLevel(Integer.parseInt(fields[offset + 13]), Integer.parseInt(fields[offset+33])),
                                new PriceLevel(Integer.parseInt(fields[offset + 14]), Integer.parseInt(fields[offset+34])),
                                new PriceLevel(Integer.parseInt(fields[offset + 15]), Integer.parseInt(fields[offset+35])),
                                new PriceLevel(Integer.parseInt(fields[offset + 16]), Integer.parseInt(fields[offset+36])),
                                new PriceLevel(Integer.parseInt(fields[offset + 17]), Integer.parseInt(fields[offset+37])),
                                new PriceLevel(Integer.parseInt(fields[offset + 18]), Integer.parseInt(fields[offset+38])),
                                new PriceLevel(Integer.parseInt(fields[offset + 19]), Integer.parseInt(fields[offset+39])),
                                new PriceLevel(Integer.parseInt(fields[offset + 20]), Integer.parseInt(fields[offset+40])),
                                new PriceLevel(Integer.parseInt(fields[offset + 21]), Integer.parseInt(fields[offset+41])),
                                new PriceLevel(Integer.parseInt(fields[offset + 22]), Integer.parseInt(fields[offset+42]))),
                        Integer.parseInt(fields[offset + 43]),
                        Integer.parseInt(fields[offset + 44])
                );

                String hourClassCode = field(fields, offset + HOUR_CLS_CODE);
                Integer quoteBasePrice = quoteBasePrice(fields, offset);
                // 최신 호가·거래 상태는 그 종목 레인에서 (체결 틱과 도착 순서대로, Redis 저장 실패와 무관)
                stockTickExecutor.execute(stockCode, () -> {
                    quoteBook.update(bidAskPriceTickMessage);
                    stockTradingState.onQuote(stockCode, hourClassCode, quoteBasePrice);
                });
                stockServerBidAskPriceRepository.save(bidAskPriceTickMessage);
                redisBidAskPriceEventPublisher.publish(
                        BidAskPriceTickEvent.fromMessage(bidAskPriceTickMessage));
            } catch (NumberFormatException e) {
                log.warn("[BIDASK 파싱 실패] 처리 불가 데이터 무시. stockCode={}, message={}",
                        stockCode, e.getMessage());
            }
        }
    }

    /** 호가로 구한 기준가 = 예상 체결가 − 예상 체결 전일 대비 (필드가 없거나 숫자가 아니면 null) */
    static Integer quoteBasePrice(String[] fields, int offset) {
        try {
            String expected = field(fields, offset + ANTC_CNPR);
            String diff = field(fields, offset + ANTC_CNTG_VRSS);
            if (diff == null || diff.isBlank()) {
                return null;
            }
            int base = (expected == null || expected.isBlank() ? 0 : Integer.parseInt(expected.trim()))
                    - Integer.parseInt(diff.trim());
            return base > 0 ? base : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String field(String[] fields, int index) {
        return index < fields.length ? fields[index] : null;
    }
}
