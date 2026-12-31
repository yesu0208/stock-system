package arile.toy.stocksystem.accountserver.userstock.repository;

import arile.toy.stocksystem.accountserver.userstock.entity.UserStockEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface UserStockRepository extends JpaRepository<UserStockEntity, Long> {
    Optional<UserStockEntity> findByUsernameAndStockCode(String username, String stockCode);
    List<UserStockEntity> findByUsername(String username);

    /** 계좌 초기화 */
    void deleteByUsername(String username);

    /** 기업 행위(분할·병합·배당) 대상 보유자 */
    List<UserStockEntity> findByStockCode(String stockCode);
}
