package arile.toy.stocksystem.bffserver.security.totp;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

public interface RecoveryCodeRepository extends JpaRepository<RecoveryCodeEntity, Long> {

    /**
     * 아직 쓰지 않은 코드면 사용 시각을 기록 (1 이면 사용 성공, 0 이면 없거나 이미 쓴 코드)
     * 조건과 기록이 한 문장이라 같은 코드로 동시에 보낸 두 요청 중 하나만 1 을 받음
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update RecoveryCodeEntity c set c.usedAt = :now "
            + "where c.username = :username and c.codeHash = :codeHash and c.usedAt is null")
    int markUsed(@Param("username") String username, @Param("codeHash") String codeHash, @Param("now") Instant now);

    long countByUsernameAndUsedAtIsNull(String username);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from RecoveryCodeEntity c where c.username = :username")
    void deleteByUsername(@Param("username") String username);
}
