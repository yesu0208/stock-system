package arile.toy.stocksystem.stockserver.external.stock.handler;

import arile.toy.stocksystem.stockserver.external.stock.TickMessages;
import arile.toy.stocksystem.stockserver.external.stock.event.BidAskPriceTickEvent;
import arile.toy.stocksystem.stockserver.external.stock.event.PriceLevel;
import arile.toy.stocksystem.stockserver.external.stock.event.StockSummaryTickEvent;
import arile.toy.stocksystem.stockserver.external.stock.event.publisher.RedisBidAskPriceEventPublisher;
import arile.toy.stocksystem.stockserver.external.stock.event.publisher.RedisStockSummaryEventPublisher;
import arile.toy.stocksystem.stockserver.external.stock.executor.StockTickExecutor;
import arile.toy.stocksystem.stockserver.external.stock.message.BidAskPriceTickMessage;
import arile.toy.stocksystem.stockserver.external.stock.message.StockSummaryTickMessage;
import arile.toy.stocksystem.stockserver.external.stock.repository.StockServerRedisBidAskPriceRepository;
import arile.toy.stocksystem.stockserver.external.stock.repository.StockServerRedisStockSummaryRepository;
import arile.toy.stocksystem.stockserver.market.state.StockTradingState;
import arile.toy.stocksystem.stockserver.trade.quote.QuoteBook;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.*;

@DisplayName("[Handler] 호가·요약·상태 메시지 처리 테스트")
@ExtendWith(MockitoExtension.class)
class QuoteTickMessageHandlerTest {

    @Nested
    @DisplayName("호가")
    class BidAsk {

        @Mock private RedisBidAskPriceEventPublisher publisher;
        @Mock private StockServerRedisBidAskPriceRepository repository;
        @Mock private StockTradingState stockTradingState;
        @Mock private StockTickExecutor stockTickExecutor;
        private final QuoteBook quoteBook = new QuoteBook();
        private BidAskPriceTickMessageHandler sut;

        @BeforeEach
        void setUp() {
            // 레인 실행을 바로 실행으로 대체
            lenient().doAnswer(inv -> {
                inv.<Runnable>getArgument(1).run();
                return null;
            }).when(stockTickExecutor).execute(anyString(), any(Runnable.class));
            sut = new BidAskPriceTickMessageHandler(publisher, repository, quoteBook, stockTradingState, stockTickExecutor);
        }

        @DisplayName("매도·매수 10호가와 잔량, 총잔량을 파싱해 저장·발행한다")
        @Test
        void givenTick_whenHandling_thenParsesLevels() {

            sut.handle(TickMessages.message("H0STASP0", TickMessages.bidAskRecord("005930")));

            ArgumentCaptor<BidAskPriceTickMessage> captor = ArgumentCaptor.forClass(BidAskPriceTickMessage.class);
            then(repository).should().save(captor.capture());
            BidAskPriceTickMessage message = captor.getValue();
            assertThat(message.asks()).hasSize(10).first().isEqualTo(new PriceLevel(70_000, 1));
            assertThat(message.bids()).hasSize(10).first().isEqualTo(new PriceLevel(71_000, 11));
            assertThat(message.totalAskNum()).isEqualTo(210);
            then(publisher).should().publish(new BidAskPriceTickEvent("005930"));
        }

        @DisplayName("최신 호가와 호가 시간 구분·기준가(예상 체결가 − 예상 체결 전일 대비)를 그 종목 레인에서 반영한다")
        @Test
        void givenAuctionQuote_whenHandling_thenUpdatesStateOnLane() {
            String[] record = TickMessages.bidAskRecord("005930");
            record[2] = "A";
            record[47] = "176100";
            record[50] = "-5000";

            sut.handle(TickMessages.message("H0STASP0", record));

            then(stockTickExecutor).should().execute(eq("005930"), any(Runnable.class));
            then(stockTradingState).should().onQuote("005930", "A", 181_100);
            assertThat(quoteBook.hasSnapshot("005930")).isTrue();
        }

        @DisplayName("예상 체결가가 0 이면 기준가 = −(예상 체결 전일 대비), 전일 대비가 비어 있으면 기준가 없음")
        @Test
        void quoteBasePrice() {
            String[] noExpected = TickMessages.bidAskRecord("005930");
            noExpected[50] = "-181100";
            String[] blank = TickMessages.bidAskRecord("005930");
            blank[50] = "";

            assertThat(BidAskPriceTickMessageHandler.quoteBasePrice(noExpected, 0)).isEqualTo(181_100);
            assertThat(BidAskPriceTickMessageHandler.quoteBasePrice(blank, 0)).isNull();
            assertThat(BidAskPriceTickMessageHandler.quoteBasePrice(new String[10], 0)).isNull();
        }

        @DisplayName("필드 수를 레코드 수로 나눠 레코드 크기를 정한다 (60개 필드 레코드 두 건)")
        @Test
        void givenShortRecords_whenHandling_thenSplitsByCount() {
            String[] a = Arrays.copyOf(TickMessages.bidAskRecord("005930"), 60);
            String[] b = Arrays.copyOf(TickMessages.bidAskRecord("000660"), 60);

            sut.handle(TickMessages.message("H0STASP0", a, b));

            then(repository).should().save(argThat(m -> m.stockCode().equals("005930")));
            then(repository).should().save(argThat(m -> m.stockCode().equals("000660")));
        }

        @DisplayName("파싱할 수 없는 레코드는 건너뛰고 다음 레코드를 처리한다")
        @Test
        void givenInvalidRecord_whenHandling_thenSkipsIt() {
            String[] invalid = TickMessages.bidAskRecord("005930");
            invalid[3] = "abc";

            sut.handle(TickMessages.message("H0STASP0", invalid, TickMessages.bidAskRecord("000660")));

            then(repository).should().save(argThat(m -> m.stockCode().equals("000660")));
            then(repository).shouldHaveNoMoreInteractions();
        }
    }

    @Nested
    @DisplayName("요약")
    class Summary {

        @Mock private RedisStockSummaryEventPublisher publisher;
        @Mock private StockServerRedisStockSummaryRepository repository;

        @DisplayName("파싱된 현재가·전일 대비를 저장·발행한다 (파싱 실패 레코드는 파서가 null 로 걸러 냄)")
        @Test
        void givenTicks_whenHandling_thenSavesValid() {
            var sut = new StockSummaryTickMessageHandler(publisher, repository);

            sut.process(new StockSummaryTickMessage("005930", 70_000, -300));

            then(repository).should().save(new StockSummaryTickMessage("005930", 70_000, -300));
            then(repository).shouldHaveNoMoreInteractions();
            then(publisher).should().publish(new StockSummaryTickEvent("005930"));
        }
    }

    @Nested
    @DisplayName("상태")
    class State {

        @DisplayName("구독 결과·PINGPONG·깨진 JSON 모두 예외 없이 처리한다")
        @Test
        void givenStateMessages_whenHandling_thenDoesNotThrow() {
            var sut = new StateTickMessageHandler(new ObjectMapper());

            assertThatNoException().isThrownBy(() -> {
                sut.handle("{\"body\":{\"msg1\":\"SUBSCRIBE SUCCESS\"}}");
                sut.handle("{\"body\":{\"msg1\":\"UNSUBSCRIBE SUCCESS\"}}");
                sut.handle("{\"body\":{\"msg1\":\"UNSUBSCRIBE ERROR(not found!)\"}}");
                sut.handle("{\"body\":{\"msg1\":\"ALREADY IN SUBSCRIBE\"}}");
                sut.handle("{\"body\":{\"msg1\":\"OTHER\"}}");
                sut.handle("{\"header\":{\"tr_id\":\"PINGPONG\",\"datetime\":\"20260925090000\"}}");
                sut.handle("{not json");
            });
        }
    }
}
