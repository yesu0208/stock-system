package arile.toy.stocksystem.accountserver.leverage.repository;

import arile.toy.stocksystem.accountserver.leverage.dto.LeverageRatio;
import arile.toy.stocksystem.accountserver.leverage.entity.LeverageLiquidationEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("[Repository] 강제 청산 내역 저장소 테스트")
@DataJpaTest
class LeverageLiquidationRepositoryTest {

    @Autowired private LeverageLiquidationRepository sut;

    private LeverageLiquidationEntity save(String username, String stockCode, Instant liquidatedAt) {
        LeverageLiquidationEntity entity = LeverageLiquidationEntity.of(
                username, stockCode, LeverageRatio.X2, 10, 48_000L, 480_000L, 500_000L, 20_000L);
        LeverageLiquidationEntity saved = sut.saveAndFlush(entity);
        saved.setLiquidatedAt(liquidatedAt);   // @PrePersist 가 넣은 시각을 테스트용 시각으로 바꿈
        return sut.saveAndFlush(saved);
    }

    @DisplayName("사용자의 청산 내역만 최신순으로 가져오고, 다음 페이지가 있는지 알려 준다")
    @Test
    void givenLiquidations_whenFindingByUser_thenNewestFirst() {
        save("user1", "005930", Instant.parse("2026-12-29T11:10:00Z"));
        save("user1", "000660", Instant.parse("2026-12-30T11:10:00Z"));
        save("user2", "005930", Instant.parse("2026-12-31T11:10:00Z"));
        save("user1", "035420", Instant.parse("2026-12-28T11:10:00Z"));

        var first = sut.findByUsernameOrderByLiquidatedAtDescLiquidationIdDesc("user1", PageRequest.of(0, 2));
        var second = sut.findByUsernameOrderByLiquidatedAtDescLiquidationIdDesc("user1", PageRequest.of(1, 2));

        assertThat(first.getContent()).extracting(LeverageLiquidationEntity::getStockCode)
                .containsExactly("000660", "005930");
        assertThat(first.hasNext()).isTrue();
        assertThat(second.getContent()).extracting(LeverageLiquidationEntity::getStockCode)
                .containsExactly("035420");
        assertThat(second.hasNext()).isFalse();
    }

    @DisplayName("같은 시각에 청산된 내역은 나중에 저장된 것이 먼저 온다")
    @Test
    void givenSameTime_whenFinding_thenLaterSavedFirst() {
        Instant sameTime = Instant.parse("2026-12-30T11:10:00Z");
        save("user1", "005930", sameTime);
        save("user1", "000660", sameTime);

        var result = sut.findByUsernameOrderByLiquidatedAtDescLiquidationIdDesc("user1", PageRequest.of(0, 10));

        assertThat(result.getContent()).extracting(LeverageLiquidationEntity::getStockCode)
                .containsExactly("000660", "005930");
    }
}
