package arile.toy.stocksystem.stockserver.trade.outbox.repository;

import arile.toy.stocksystem.stockserver.trade.outbox.entity.OutboxStatus;
import arile.toy.stocksystem.stockserver.trade.outbox.entity.TradeOutboxEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public interface TradeOutboxRepository extends JpaRepository<TradeOutboxEntity, Long> {

    List<TradeOutboxEntity> findTop100ByStatusOrderByOutboxIdAsc(OutboxStatus status);

    /**
     * 이 서버 그룹이 만든 미발행 이벤트를 잠그고 가져옴
     * - 그룹으로 나누지 않으면 A·B 두 서버가 같은 행을 읽어 둘 다 발행한다(중복)
     * - SKIP LOCKED 는 쓰지 않음: 같은 그룹 인스턴스가 잠시 두 개일 때(배포 겹침) 배치가 나뉘면 체결 순서가 뒤바뀔 수 있으므로,
     *   일반 FOR UPDATE 로 앞 배치가 끝날 때까지 기다리게 해 ID 순서를 지킴
     * - publisher_group 이 없는 옛 행(마이그레이션 전)은 어느 그룹이든 발행
     */
    @Query(value = """
            SELECT * FROM trade_outbox_events
            WHERE status = 'PENDING' AND (publisher_group = :publisherGroup OR publisher_group IS NULL)
            ORDER BY outbox_id
            LIMIT 100
            FOR UPDATE
            """, nativeQuery = true)
    List<TradeOutboxEntity> lockPendingForGroup(@Param("publisherGroup") String publisherGroup);

    /** 미발행 적체 알림용 */
    long countByStatus(OutboxStatus status);

    /** 발행 끝난 지 오래된 이벤트 정리 */
    @Modifying
    @Query("delete from TradeOutboxEntity o where o.status = :status and o.publishedDateTime < :before")
    int deletePublishedBefore(@Param("status") OutboxStatus status, @Param("before") Instant before);
}
