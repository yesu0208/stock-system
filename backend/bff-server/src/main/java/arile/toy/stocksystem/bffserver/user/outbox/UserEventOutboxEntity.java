package arile.toy.stocksystem.bffserver.user.outbox;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * 회원가입 이벤트 outbox
 * 회원 저장 후 바로 Redis 스트림에 발행하면, 발행이 실패했을 때 계좌 없는 회원이 생기고 다시 보낼 방법이 없다.
 * 회원 저장과 같은 트랜잭션에 이벤트를 기록하고, UserEventOutboxPublisher 가 발행될 때까지 재시도한다.
 * account-server 는 createAccountIfAbsent 로 중복 이벤트를 무시하므로 여러 번 보내도 안전하다.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "user_event_outbox")
public class UserEventOutboxEntity {

    public static final String USER_CREATED = "USER_CREATED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long userEventId;

    @Column(nullable = false, length = 50)
    private String eventType;

    @Column(nullable = false)
    private String username;

    @Column(nullable = false)
    private boolean published;

    @Column(nullable = false)
    private Instant createdDateTime;

    private Instant publishedDateTime;

    public static UserEventOutboxEntity userCreated(String username) {
        UserEventOutboxEntity entity = new UserEventOutboxEntity();
        entity.eventType = USER_CREATED;
        entity.username = username;
        entity.published = false;
        entity.createdDateTime = Instant.now();
        return entity;
    }

    public void markPublished() {
        this.published = true;
        this.publishedDateTime = Instant.now();
    }
}
