package arile.toy.stocksystem.stockserver.useraccount.outbox;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Duration;
import java.time.Instant;

/**
 * account-server 로 보낼 환불·무효화 명령 outbox
 *
 * 취소 트랜잭션 안에서 HTTP 로 바로 환불하면:
 * - 주문 행 잠금(FOR UPDATE)을 HTTP 응답(최대 10초)까지 쥐고 있어, 같은 주문을 체결하려는 시세 스레드가 멈춤
 * - 환불 뒤 커밋이 실패하면 주문은 OPEN 으로 돌아가는데 돈은 환불된 상태가 되고, 재시도 때 또 환불됨
 * 그래서 취소와 같은 트랜잭션에서 명령만 기록하고, 커밋된 뒤 AccountCommandOutboxPublisher 가 보낸다.
 * requestId 로 account-server 가 한 번만 반영하므로 여러 번 보내도 안전하다.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "account_command_outbox")
public class AccountCommandOutboxEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long accountCommandId;

    @Column(nullable = false, unique = true, length = 150)
    private String requestId;

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private AccountCommandType commandType;

    @Column(nullable = false)
    private String username;

    private String stockCode;

    @Column(length = 20)
    private String leverageRatio;

    private Long amount;

    private Integer quantity;

    /** 환불·무효화할 예약이 잡힌 시각 (account-server 가 마지막 정산 시각과 비교) */
    private Instant reservedAt;

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private AccountCommandStatus status;

    @Column(nullable = false)
    private Integer attempts;

    @Column(length = 500)
    private String lastError;

    @Column(nullable = false)
    private Instant nextAttemptAt;

    @Column(nullable = false)
    private Instant createdDateTime;

    @Column(nullable = false)
    private Instant updatedDateTime;

    public static AccountCommandOutboxEntity of(String requestId, AccountCommandType commandType, String username,
                                                String stockCode, String leverageRatio, Long amount, Integer quantity) {
        return of(requestId, commandType, username, stockCode, leverageRatio, amount, quantity, null);
    }

    public static AccountCommandOutboxEntity of(String requestId, AccountCommandType commandType, String username,
                                                String stockCode, String leverageRatio, Long amount, Integer quantity,
                                                Instant reservedAt) {
        AccountCommandOutboxEntity entity = new AccountCommandOutboxEntity();
        entity.reservedAt = reservedAt;
        Instant now = Instant.now();
        entity.requestId = requestId;
        entity.commandType = commandType;
        entity.username = username;
        entity.stockCode = stockCode;
        entity.leverageRatio = leverageRatio;
        entity.amount = amount;
        entity.quantity = quantity;
        entity.status = AccountCommandStatus.PENDING;
        entity.attempts = 0;
        entity.nextAttemptAt = now;
        entity.createdDateTime = now;
        entity.updatedDateTime = now;
        return entity;
    }

    /** 다른 인스턴스가 같은 명령을 동시에 보내지 않도록 잠시 미룸 (처리 중 표시) */
    public void lease(Duration leaseTime) {
        this.nextAttemptAt = Instant.now().plus(leaseTime);
        this.updatedDateTime = Instant.now();
    }

    public void markDone(String note) {
        this.status = AccountCommandStatus.DONE;
        this.lastError = truncate(note);
        this.updatedDateTime = Instant.now();
    }

    /** 일시 오류: 지수 백오프로 다시 시도, 한도를 넘으면 FAILED */
    public void markRetry(String error, int maxAttempts) {
        this.attempts = this.attempts + 1;
        this.lastError = truncate(error);
        this.updatedDateTime = Instant.now();
        if (this.attempts >= maxAttempts) {
            this.status = AccountCommandStatus.FAILED;
            return;
        }
        long backoffSeconds = Math.min(60L, 1L << Math.min(this.attempts, 6));
        this.nextAttemptAt = Instant.now().plusSeconds(backoffSeconds);
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() > 500 ? value.substring(0, 500) : value;
    }
}
