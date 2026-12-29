package arile.toy.stocksystem.accountserver.ledger.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * 현금 원장 (추가만 하고 수정·삭제하지 않음)
 *
 * 수수료·세금·이자·실현손익을 잔고 변화와 함께 남겨, 잔고가 왜 이 값인지 설명할 수 있게 한다.
 * 잔고를 바꾸는 모든 트랜잭션(체결 반영·이자·청산·계좌 개설)에서 같은 트랜잭션으로 한 줄씩 남긴다.
 * - 대사: 사용자별 amount 합계 == user_accounts.balance (정산 대사의 근거)
 * - 같은 사건이 두 번 기록되지 않도록 (username, ref_type, ref_id) 유니크
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "cash_ledger",
        uniqueConstraints = @UniqueConstraint(name = "uk_cash_ledger_ref", columnNames = {"username", "refType", "refId"}))
public class CashLedgerEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long ledgerId;

    @Column(nullable = false)
    private String username;

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private LedgerRefType refType;

    /** 예: trade:005930:123, interest:7:2026-12-24, liquidation:7, initial */
    @Column(nullable = false, length = 100)
    private String refId;

    /** 잔고 변화량 (들어오면 +, 나가면 −) */
    @Column(nullable = false)
    private Long amount;

    /** 이 줄을 반영한 뒤의 잔고 */
    @Column(nullable = false)
    private Long balanceAfter;

    @Column(nullable = false)
    private Instant createdAt;

    public static CashLedgerEntity of(String username, LedgerRefType refType, String refId, long amount, long balanceAfter) {
        CashLedgerEntity entity = new CashLedgerEntity();
        entity.username = username;
        entity.refType = refType;
        entity.refId = refId;
        entity.amount = amount;
        entity.balanceAfter = balanceAfter;
        entity.createdAt = Instant.now();
        return entity;
    }
}
