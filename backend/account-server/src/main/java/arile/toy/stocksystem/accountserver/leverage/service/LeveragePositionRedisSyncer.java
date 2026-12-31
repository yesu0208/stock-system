package arile.toy.stocksystem.accountserver.leverage.service;

import arile.toy.stocksystem.accountserver.leverage.dto.LeveragePositionInfo;
import arile.toy.stocksystem.accountserver.leverage.dto.LeverageRatio;
import arile.toy.stocksystem.accountserver.leverage.entity.LeveragePositionEntity;
import arile.toy.stocksystem.accountserver.leverage.repository.LeverageAccountRedisRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;


@Component
@RequiredArgsConstructor
public class LeveragePositionRedisSyncer {

    private final LeverageAccountRedisRepository leverageAccountRedisRepository;

    /**
     * 포지션 하나만 Redis 안에서 원자적으로 바꿈
     * (JSON 전체를 읽고-고치고-쓰면 동시에 다른 포지션을 바꿀 때 한쪽 변경이 사라짐)
     */
    public void sync(LeveragePositionEntity position) {
        leverageAccountRedisRepository.upsertPosition(
                position.getUsername(),
                LeverageAccountRedisRepository.positionKey(position.getStockCode(), position.getLeverageRatio()),
                LeveragePositionInfo.of(
                        position.getQuantity(),
                        position.getAvailableQuantity(),
                        position.getPurchaseAmount(),
                        position.getCostAmount(),
                        position.getLoanAmount(),
                        position.getMarginStatus().name()
                ));
    }

    public void remove(String username, String stockCode, LeverageRatio leverageRatio) {
        leverageAccountRedisRepository.removePosition(username,
                LeverageAccountRedisRepository.positionKey(stockCode, leverageRatio));
    }
}
