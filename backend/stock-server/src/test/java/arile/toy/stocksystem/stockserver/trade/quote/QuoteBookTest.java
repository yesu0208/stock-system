package arile.toy.stocksystem.stockserver.trade.quote;

import arile.toy.stocksystem.stockserver.external.stock.event.PriceLevel;
import arile.toy.stocksystem.stockserver.external.stock.message.BidAskPriceTickMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("[Quote] 최신 호가·가져간 수량 테스트")
class QuoteBookTest {

    private final QuoteBook sut = new QuoteBook();

    private void snapshot() {
        sut.update(new BidAskPriceTickMessage(null, "005930",
                List.of(new PriceLevel(70_100, 3), new PriceLevel(70_200, 5), new PriceLevel(0, 0)),
                List.of(new PriceLevel(70_000, 7), new PriceLevel(69_900, 2)), 0, 0));
    }

    @Test
    @DisplayName("지정가 안쪽 호가만, 가져간 만큼 빼고, 새 스냅샷이 오면 다시 채운다")
    void levelsAndTaking() {
        snapshot();

        assertThat(sut.askLevelsUpTo("005930", 70_100)).containsExactly(new QuoteBook.Level(70_100, 3));
        sut.takeAsk("005930", 70_100, 2);
        assertThat(sut.askLevelsUpTo("005930", 70_200))
                .containsExactly(new QuoteBook.Level(70_100, 1), new QuoteBook.Level(70_200, 5));
        assertThat(sut.bidLevelsDownTo("005930", 69_900))
                .containsExactly(new QuoteBook.Level(70_000, 7), new QuoteBook.Level(69_900, 2));

        snapshot();
        assertThat(sut.askLevelsUpTo("005930", 70_100)).containsExactly(new QuoteBook.Level(70_100, 3));
    }

    @Test
    @DisplayName("같은 가격의 대기 물량 (없거나 스냅샷이 없으면 0)")
    void resting() {
        assertThat(sut.restingQuantity("005930", true, 70_000)).isZero();
        snapshot();
        assertThat(sut.restingQuantity("005930", true, 70_000)).isEqualTo(7);
        assertThat(sut.restingQuantity("005930", false, 70_200)).isEqualTo(5);
        assertThat(sut.restingQuantity("005930", true, 70_050)).isZero();
    }
}
