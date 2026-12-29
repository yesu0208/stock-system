package arile.toy.stocksystem.stockserver.trailingstop.repository;

import arile.toy.stocksystem.stockserver.trailingstop.dto.TrailingStopStatus;
import arile.toy.stocksystem.stockserver.trailingstop.entity.TrailingStopEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

@Repository
public interface TrailingStopRepository extends JpaRepository<TrailingStopEntity, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TrailingStopEntity t where t.trailingStopId = :trailingStopId")
    Optional<TrailingStopEntity> findByIdForUpdate(@Param("trailingStopId") Long trailingStopId);

    default List<TrailingStopEntity> findAllUntriggered(List<String> stockCodes) {
        List<TrailingStopStatus> openStatuses = Arrays.stream(TrailingStopStatus.values())
                .filter(TrailingStopStatus::isOpen)
                .toList();
        return findAllByTrailingStopStatusInAndStockCodeIn(openStatuses, stockCodes);
    }

    List<TrailingStopEntity> findAllByTrailingStopStatusInAndStockCodeIn(List<TrailingStopStatus> statuses, List<String> stockCodes);

    /**
     * warmup 용: since(오늘 0시 KST) 이후 접수분만 메모리에 올림.
     * 날짜로 걸러, 마감 정리에 실패한 전날 항목이 다음 날 다시 매칭·발동 대상이 되지 않게 함
     */
    default List<TrailingStopEntity> findAllUntriggeredSince(List<String> stockCodes, Instant since) {
        return findAllByTrailingStopStatusInAndStockCodeInAndOrderTimeGreaterThanEqual(openStatusesTrailingStopEntity(), stockCodes, since);
    }

    /** 장 전 정리 용: before 이전에 접수돼 아직 열린 항목 (마감 정리 실패분) */
    default List<TrailingStopEntity> findAllUntriggeredBefore(List<String> stockCodes, Instant before) {
        return findAllByTrailingStopStatusInAndStockCodeInAndOrderTimeLessThan(openStatusesTrailingStopEntity(), stockCodes, before);
    }

    private static List<TrailingStopStatus> openStatusesTrailingStopEntity() {
        return Arrays.stream(TrailingStopStatus.values())
                .filter(TrailingStopStatus::isOpen)
                .toList();
    }

    List<TrailingStopEntity> findAllByTrailingStopStatusInAndStockCodeInAndOrderTimeGreaterThanEqual(List<TrailingStopStatus> statuses, List<String> stockCodes, Instant since);

    List<TrailingStopEntity> findAllByTrailingStopStatusInAndStockCodeInAndOrderTimeLessThan(List<TrailingStopStatus> statuses, List<String> stockCodes, Instant before);

    @Query("""
            select t from TrailingStopEntity t
            where t.username = :username
            and (:stockCode is null or t.stockCode = :stockCode)
            and (:statuses is null or t.trailingStopStatus in :statuses)
            and (:from is null or t.orderTime >= :from)
            and (:to is null or t.orderTime <= :to)
            order by t.orderTime desc
            """)
    Page<TrailingStopEntity> search(
            @Param("username") String username,
            @Param("stockCode") String stockCode,
            @Param("statuses") List<TrailingStopStatus> statuses,
            @Param("from") Instant from,
            @Param("to") Instant to,
            Pageable pageable);

    /**
     * 추적 중인 기준가·발동가를 저장. 이미 발동·취소된 트레일링 스탑은 갱신하지 않도록 상태 조건을 둠.
     * @return 갱신된 행 수 (0이면 이미 종료된 트레일링 스탑)
     */
    @Modifying
    @Transactional
    @Query("""
            update TrailingStopEntity t
            set t.currentBasePrice = :currentBasePrice, t.currentTriggerPrice = :currentTriggerPrice
            where t.trailingStopId = :trailingStopId and t.trailingStopStatus = :status
            """)
    int updateTrail(@Param("trailingStopId") Long trailingStopId,
                    @Param("currentBasePrice") Integer currentBasePrice,
                    @Param("currentTriggerPrice") Integer currentTriggerPrice,
                    @Param("status") TrailingStopStatus status);
}
