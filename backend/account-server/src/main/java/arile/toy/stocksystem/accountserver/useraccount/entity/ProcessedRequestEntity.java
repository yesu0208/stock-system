package arile.toy.stocksystem.accountserver.useraccount.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

import java.time.Instant;

/**
 * DB 로 처리하는 예약·환불(레버리지 수량)의 요청 결과 기록.
 * 현금·현물 수량은 Redis Lua 가 결과를 기억하지만, 레버리지 수량 예약은 DB(FOR UPDATE)로 처리하므로
 * 같은 트랜잭션 안에서 결과를 함께 저장해야 롤백·재시도에도 한 번만 반영된다.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "processed_requests")
public class ProcessedRequestEntity implements Persistable<String> {

    @Id
    @Column(length = 150)
    private String requestId;

    @Column(nullable = false)
    private boolean result;

    @Column(nullable = false)
    private Instant processedAt;

    /** ID 를 직접 정하는 엔티티라 save() 가 merge(UPDATE)로 가지 않도록 새 엔티티임을 표시 → 중복이면 INSERT 가 실패 */
    @Transient
    private boolean newEntity = true;

    @Override
    public String getId() {
        return requestId;
    }

    @Override
    public boolean isNew() {
        return newEntity;
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.newEntity = false;
    }

    /** 무효화된 예약은 결과를 실패로 바꿔, 같은 requestId 로 다시 예약을 요청해도 '예약됨'으로 착각하지 않게 함 */
    public void markVoided() {
        this.result = false;
        this.processedAt = Instant.now();
    }

    public static ProcessedRequestEntity of(String requestId, boolean result) {
        ProcessedRequestEntity entity = new ProcessedRequestEntity();
        entity.requestId = requestId;
        entity.result = result;
        entity.processedAt = Instant.now();
        return entity;
    }
}
