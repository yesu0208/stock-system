package arile.toy.stocksystem.accountserver.trade.repository;

import arile.toy.stocksystem.accountserver.trade.entity.AppliedTradeEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;

@Repository
public interface AppliedTradeRepository extends JpaRepository<AppliedTradeEntity, Long> {

    boolean existsByStockCodeAndTradeId(String stockCode, Long tradeId);

    /** 재처리 기간이 지난 반영 기록 정리 (체결 재전송은 며칠 안에 끝남) */
    @Modifying
    @Query("delete from AppliedTradeEntity a where a.appliedAt < :before")
    int deleteAppliedBefore(@Param("before") Instant before);
}
