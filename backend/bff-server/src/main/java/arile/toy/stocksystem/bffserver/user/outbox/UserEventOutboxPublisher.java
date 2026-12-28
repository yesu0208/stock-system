package arile.toy.stocksystem.bffserver.user.outbox;

import arile.toy.stocksystem.bffserver.user.event.UserCreatedEvent;
import arile.toy.stocksystem.bffserver.user.event.publisher.UserCreatedEventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** 회원가입 이벤트를 발행될 때까지 1초마다 재시도 */
@Component
@RequiredArgsConstructor
@Slf4j
public class UserEventOutboxPublisher {

    private final UserEventOutboxRepository repository;
    private final UserCreatedEventPublisher userCreatedEventPublisher;

    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void publishPending() {
        List<UserEventOutboxEntity> events = repository.lockUnpublished();
        for (UserEventOutboxEntity event : events) {
            try {
                userCreatedEventPublisher.publishUserCreatedEvent(UserCreatedEvent.of(event.getUsername()));
                event.markPublished();
            } catch (Exception e) {
                // 이번 주기는 중단하고 다음 주기에 다시 시도 (발행된 것은 위에서 표시됨)
                log.error("User event publish failed. Retry next poll. userEventId={}, username={}",
                        event.getUserEventId(), event.getUsername(), e);
                break;
            }
        }
    }
}
