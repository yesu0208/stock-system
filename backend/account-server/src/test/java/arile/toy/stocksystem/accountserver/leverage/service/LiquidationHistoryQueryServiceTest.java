package arile.toy.stocksystem.accountserver.leverage.service;

import arile.toy.stocksystem.accountserver.leverage.dto.LeverageRatio;
import arile.toy.stocksystem.accountserver.leverage.entity.LeverageLiquidationEntity;
import arile.toy.stocksystem.accountserver.leverage.repository.LeverageLiquidationRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.SliceImpl;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class LiquidationHistoryQueryServiceTest {

    @Mock private LeverageLiquidationRepository leverageLiquidationRepository;

    @InjectMocks private LiquidationHistoryQueryService sut;

    @Test
    @DisplayName("청산 내역을 응답 항목으로 바꾸고 다음 페이지 여부를 그대로 넘긴다")
    void mapsEntities() {
        LeverageLiquidationEntity entity = LeverageLiquidationEntity.of(
                "user1", "005930", LeverageRatio.X2, 10, 48_000L, 480_000L, 500_000L, 20_000L);
        entity.setLiquidationId(7L);
        entity.setLiquidatedAt(Instant.parse("2026-12-30T11:10:00Z"));
        given(leverageLiquidationRepository.findByUsernameOrderByLiquidatedAtDescLiquidationIdDesc(
                "user1", PageRequest.of(1, 20)))
                .willReturn(new SliceImpl<>(List.of(entity), PageRequest.of(1, 20), true));

        var response = sut.getHistory("user1", 1, 20);

        assertThat(response.hasNext()).isTrue();
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.liquidationId()).isEqualTo(7L);
            assertThat(item.stockCode()).isEqualTo("005930");
            assertThat(item.leverageRatio()).isEqualTo(LeverageRatio.X2);
            assertThat(item.liquidatedQuantity()).isEqualTo(10);
            assertThat(item.settlementPrice()).isEqualTo(48_000L);
            assertThat(item.proceeds()).isEqualTo(480_000L);
            assertThat(item.repaidLoanAmount()).isEqualTo(500_000L);
            assertThat(item.shortfall()).isEqualTo(20_000L);
            assertThat(item.liquidatedAt()).isEqualTo(Instant.parse("2026-12-30T11:10:00Z"));
        });
    }

    @Test
    @DisplayName("음수 페이지는 0으로, 개수는 1~100 으로 보정해 조회한다")
    void boundsPageAndSize() {
        given(leverageLiquidationRepository.findByUsernameOrderByLiquidatedAtDescLiquidationIdDesc(
                "user1", PageRequest.of(0, 100)))
                .willReturn(new SliceImpl<>(List.of(), PageRequest.of(0, 100), false));

        var response = sut.getHistory("user1", -3, 1_000);

        assertThat(response.items()).isEmpty();
        assertThat(response.hasNext()).isFalse();
        verify(leverageLiquidationRepository).findByUsernameOrderByLiquidatedAtDescLiquidationIdDesc(
                "user1", PageRequest.of(0, 100));
    }
}
