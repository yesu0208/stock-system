package arile.toy.stocksystem.bffserver.user.outbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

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
}
