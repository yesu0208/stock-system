package arile.toy.stocksystem.bffserver.user.outbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public interface UserEventOutboxRepository extends JpaRepository<UserEventOutboxEntity, Long> {

    @Query(value = """
            SELECT * FROM user_event_outbox
            WHERE published = false
            ORDER BY user_event_id
            LIMIT 100
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<UserEventOutboxEntity> lockUnpublished();

    /** 발행 끝난 지 오래된 이벤트 정리 */
    @Modifying
    @Query("delete from UserEventOutboxEntity e where e.published = true and e.publishedDateTime < :before")
    int deletePublishedBefore(@Param("before") Instant before);
}
