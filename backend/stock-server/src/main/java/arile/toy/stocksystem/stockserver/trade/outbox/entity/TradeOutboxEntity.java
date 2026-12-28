package arile.toy.stocksystem.stockserver.trade.outbox.entity;

import jakarta.persistence.*;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter
@EqualsAndHashCode
@Entity
@Table(name = "trade_outbox_events")
public class TradeOutboxEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long outboxId;

    @Column(nullable = false)
    private String eventType;

    @Lob
    @Column(nullable = false, columnDefinition = "TEXT")
    private String payload;

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private OutboxStatus status;

    @Column(nullable = false)
    private Instant createdDateTime;

    private Instant publishedDateTime;

    /** 이 이벤트를 만든(=발행할) 서버 그룹. 그룹마다 자기 이벤트만 발행해 중복 발행을 없애고 종목별 순서를 지킴 */
    private String publisherGroup;

    public static TradeOutboxEntity of(String eventType, String payload) {
        return of(eventType, payload, null);
    }

    public static TradeOutboxEntity of(String eventType, String payload, String publisherGroup) {
        var entity = new TradeOutboxEntity();
        entity.setEventType(eventType);
        entity.setPayload(payload);
        entity.setStatus(OutboxStatus.PENDING);
        entity.setPublisherGroup(publisherGroup);
        return entity;
    }

    public void markPublished() {
        this.status = OutboxStatus.PUBLISHED;
        this.publishedDateTime = Instant.now();
    }

    @PrePersist
    private void prePersist() {
        this.createdDateTime = Instant.now();
    }
}
