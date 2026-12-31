package arile.toy.stocksystem.accountserver.useraccount.repository;

import arile.toy.stocksystem.accountserver.useraccount.entity.ProcessedRequestEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;

@Repository
public interface ProcessedRequestRepository extends JpaRepository<ProcessedRequestEntity, String> {

    /** 보관 기간이 지난 기록 정리 */
    @Modifying
    @Query("delete from ProcessedRequestEntity p where p.processedAt < :before")
    int deleteOlderThan(@Param("before") Instant before);

    /** 보관 기간이 지난 기록 정리, keepPrefix 로 시작하는 기록은 남김 */
    @Modifying
    @Query("delete from ProcessedRequestEntity p where p.processedAt < :before and p.requestId not like concat(:keepPrefix, '%')")
    int deleteOlderThanKeeping(@Param("before") Instant before, @Param("keepPrefix") String keepPrefix);
}
