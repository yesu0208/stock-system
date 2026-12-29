package arile.toy.stocksystem.accountserver.ledger.repository;

import arile.toy.stocksystem.accountserver.ledger.entity.CashLedgerEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface CashLedgerRepository extends JpaRepository<CashLedgerEntity, Long> {

    List<CashLedgerEntity> findAllByUsernameOrderByLedgerIdAsc(String username);

    /** 대사용: 사용자 원장 합계 (원장 도입 이전 잔고는 INITIAL 이 없을 수 있으므로 null 가능) */
    @Query("select sum(l.amount) from CashLedgerEntity l where l.username = :username")
    Long sumAmountByUsername(@Param("username") String username);
}
