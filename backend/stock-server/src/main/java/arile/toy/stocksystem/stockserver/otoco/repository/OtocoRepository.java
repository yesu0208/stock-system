package arile.toy.stocksystem.stockserver.otoco.repository;

import arile.toy.stocksystem.stockserver.otoco.dto.OtocoStatus;
import arile.toy.stocksystem.stockserver.otoco.entity.OtocoEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

@Repository
public interface OtocoRepository extends JpaRepository<OtocoEntity, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from OtocoEntity o where o.otocoId = :otocoId")
    Optional<OtocoEntity> findByIdForUpdate(@Param("otocoId") Long otocoId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from OtocoEntity o where o.entryOrderId = :entryOrderId")
    Optional<OtocoEntity> findByEntryOrderIdForUpdate(@Param("entryOrderId") Long entryOrderId);

    default List<OtocoEntity> findAllUnfinished(List<String> stockCodes) {
        List<OtocoStatus> openStatuses = Arrays.stream(OtocoStatus.values())
                .filter(OtocoStatus::isOpen)
                .toList();
        return findAllByOtocoStatusInAndStockCodeIn(openStatuses, stockCodes);
    }

    List<OtocoEntity> findAllByOtocoStatusInAndStockCodeIn(List<OtocoStatus> statuses, List<String> stockCodes);

    /**
     * warmup 용: since(오늘 0시 KST) 이후 접수분만 메모리에 올림.
     * 날짜로 걸러, 마감 정리에 실패한 전날 항목이 다음 날 다시 매칭·발동 대상이 되지 않게 함
     */
    default List<OtocoEntity> findAllUnfinishedSince(List<String> stockCodes, Instant since) {
        return findAllByOtocoStatusInAndStockCodeInAndOrderTimeGreaterThanEqual(openStatusesOtocoEntity(), stockCodes, since);
    }

    /** 장 전 정리 용: before 이전에 접수돼 아직 열린 항목 (마감 정리 실패분) */
    default List<OtocoEntity> findAllUnfinishedBefore(List<String> stockCodes, Instant before) {
        return findAllByOtocoStatusInAndStockCodeInAndOrderTimeLessThan(openStatusesOtocoEntity(), stockCodes, before);
    }

    private static List<OtocoStatus> openStatusesOtocoEntity() {
        return Arrays.stream(OtocoStatus.values())
                .filter(OtocoStatus::isOpen)
                .toList();
    }

    List<OtocoEntity> findAllByOtocoStatusInAndStockCodeInAndOrderTimeGreaterThanEqual(List<OtocoStatus> statuses, List<String> stockCodes, Instant since);

    List<OtocoEntity> findAllByOtocoStatusInAndStockCodeInAndOrderTimeLessThan(List<OtocoStatus> statuses, List<String> stockCodes, Instant before);

    @Query("""
            select o from OtocoEntity o
            where o.username = :username
            and (:stockCode is null or o.stockCode = :stockCode)
            and (:statuses is null or o.otocoStatus in :statuses)
            and (:from is null or o.orderTime >= :from)
            and (:to is null or o.orderTime <= :to)
            order by o.orderTime desc
            """)
    Page<OtocoEntity> search(
            @Param("username") String username,
            @Param("stockCode") String stockCode,
            @Param("statuses") List<OtocoStatus> statuses,
            @Param("from") Instant from,
            @Param("to") Instant to,
            Pageable pageable);
}
