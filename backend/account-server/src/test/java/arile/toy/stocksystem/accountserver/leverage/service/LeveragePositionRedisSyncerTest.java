package arile.toy.stocksystem.accountserver.leverage.service;

import arile.toy.stocksystem.accountserver.leverage.dto.LeveragePositionInfo;
import arile.toy.stocksystem.accountserver.leverage.dto.LeverageRatio;
import arile.toy.stocksystem.accountserver.leverage.dto.MarginStatus;
import arile.toy.stocksystem.accountserver.leverage.entity.LeveragePositionEntity;
import arile.toy.stocksystem.accountserver.leverage.repository.LeverageAccountRedisRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class LeveragePositionRedisSyncerTest {

    private static final String USERNAME = "user1";
    private static final String STOCK_CODE = "005930";

    @Mock
    private LeverageAccountRedisRepository leverageAccountRedisRepository;

    @InjectMocks
    private LeveragePositionRedisSyncer syncer;

    // 포지션 하나만 원자적으로 바꾸는 저장소 메서드를 부름 (다른 포지션 보존은 Lua 가 보장 → test_account_lua.py)
    @Test
    @DisplayName("sync: DB 포지션 값으로 그 포지션 하나만 넣거나 바꾼다")
    void sync_upsertsOnlyThatPosition() {
        LeveragePositionEntity position =
                LeveragePositionEntity.of(USERNAME, STOCK_CODE, LeverageRatio.X2, 10, 700_000L, 700_100L);
        position.setAvailableQuantity(6);
        position.changeMarginStatus(MarginStatus.MARGIN_CALL, LocalDate.now());

        syncer.sync(position);

        String key = LeverageAccountRedisRepository.positionKey(STOCK_CODE, LeverageRatio.X2);
        verify(leverageAccountRedisRepository).upsertPosition(USERNAME, key,
                LeveragePositionInfo.of(10, 6, 700_000L, 700_100L, 350_000L, "MARGIN_CALL"));
        verify(leverageAccountRedisRepository, never()).savePositions(any(), any());
    }

    @Test
    @DisplayName("remove: 해당 종목·배율의 포지션 하나만 지운다")
    void remove_removesOnlyTargetPosition() {
        syncer.remove(USERNAME, STOCK_CODE, LeverageRatio.X2);

        verify(leverageAccountRedisRepository).removePosition(USERNAME,
                LeverageAccountRedisRepository.positionKey(STOCK_CODE, LeverageRatio.X2));
        verify(leverageAccountRedisRepository, never()).savePositions(any(), any());
    }

}
