package arile.toy.stocksystem.accountserver.leverage.repository;

import arile.toy.stocksystem.accountserver.leverage.entity.LeverageLiquidationEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface LeverageLiquidationRepository extends JpaRepository<LeverageLiquidationEntity, Long> {

    // 사용자 청산 내역 최신순 (같은 시각이면 나중에 저장된 것부터). 인덱스 idx_leverage_liquidations_user_time
    Slice<LeverageLiquidationEntity> findByUsernameOrderByLiquidatedAtDescLiquidationIdDesc(
            String username, Pageable pageable);
}
