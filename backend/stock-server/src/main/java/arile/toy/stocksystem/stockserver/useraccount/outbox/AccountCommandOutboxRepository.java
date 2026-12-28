package arile.toy.stocksystem.stockserver.useraccount.outbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public interface AccountCommandOutboxRepository extends JpaRepository<AccountCommandOutboxEntity, Long> {

    boolean existsByRequestId(String requestId);

    long countByStatus(AccountCommandStatus status);

    /**
     * 보낼 차례가 된 명령을 잠그고 가져옴.
     * A·B 두 서버가 함께 처리하므로 SKIP LOCKED 로 서로 다른 행을 가져감 (명령끼리 순서는 무관, requestId 로 멱등)
     */
    @Query(value = """
            SELECT * FROM account_command_outbox
            WHERE status = 'PENDING' AND next_attempt_at <= :now
            ORDER BY account_command_id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<AccountCommandOutboxEntity> lockDue(@Param("now") Instant now, @Param("limit") int limit);

    /** 처리 끝난 지 오래된 명령 정리 */
    @Modifying
    @Query("delete from AccountCommandOutboxEntity c where c.status = :status and c.updatedDateTime < :before")
    int deleteByStatusBefore(@Param("status") AccountCommandStatus status, @Param("before") Instant before);
}
