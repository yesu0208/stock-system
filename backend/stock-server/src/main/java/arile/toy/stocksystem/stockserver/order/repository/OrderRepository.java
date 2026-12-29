package arile.toy.stocksystem.stockserver.order.repository;

import arile.toy.stocksystem.stockserver.order.dto.OrderStatus;
import arile.toy.stocksystem.stockserver.order.entity.OrderEntity;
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
public interface OrderRepository extends JpaRepository<OrderEntity, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from OrderEntity o where o.orderId = :orderId")
    Optional<OrderEntity> findByIdForUpdate(@Param("orderId") Long orderId);

    default List<OrderEntity> findAllUnfilled(List<String> stockCodes) {
        List<OrderStatus> openStatuses = Arrays.stream(OrderStatus.values())
                .filter(OrderStatus::isOpen)
                .toList();
        return findAllByOrderStatusInAndStockCodeIn(openStatuses, stockCodes);
    }

    List<OrderEntity> findAllByOrderStatusInAndStockCodeIn(List<OrderStatus> statuses, List<String> stockCodes);

    /**
     * warmup 용: since(오늘 0시 KST) 이후 접수분만 메모리에 올림.
     * 날짜로 걸러, 마감 정리에 실패한 전날 항목이 다음 날 다시 매칭·발동 대상이 되지 않게 함
     */
    default List<OrderEntity> findAllUnfilledSince(List<String> stockCodes, Instant since) {
        return findAllByOrderStatusInAndStockCodeInAndOrderTimeGreaterThanEqual(openStatusesOrderEntity(), stockCodes, since);
    }

    /** 장 전 정리 용: before 이전에 접수돼 아직 열린 항목 (마감 정리 실패분) */
    default List<OrderEntity> findAllUnfilledBefore(List<String> stockCodes, Instant before) {
        return findAllByOrderStatusInAndStockCodeInAndOrderTimeLessThan(openStatusesOrderEntity(), stockCodes, before);
    }

    private static List<OrderStatus> openStatusesOrderEntity() {
        return Arrays.stream(OrderStatus.values())
                .filter(OrderStatus::isOpen)
                .toList();
    }

    List<OrderEntity> findAllByOrderStatusInAndStockCodeInAndOrderTimeGreaterThanEqual(List<OrderStatus> statuses, List<String> stockCodes, Instant since);

    List<OrderEntity> findAllByOrderStatusInAndStockCodeInAndOrderTimeLessThan(List<OrderStatus> statuses, List<String> stockCodes, Instant before);

    /** 같은 사용자 요청이 이미 주문이 됐는지 */
    Optional<OrderEntity> findByUsernameAndClientOrderId(String username, String clientOrderId);

    @Query("""
            select o from OrderEntity o
            where o.username = :username
            and (:stockCode is null or o.stockCode = :stockCode)
            and (:statuses is null or o.orderStatus in :statuses)
            and (:from is null or o.orderTime >= :from)
            and (:to is null or o.orderTime <= :to)
            order by o.orderTime desc
            """)
    Page<OrderEntity> search(
            @Param("username") String username,
            @Param("stockCode") String stockCode,
            @Param("statuses") List<OrderStatus> statuses,
            @Param("from") Instant from,
            @Param("to") Instant to,
            Pageable pageable);
}
