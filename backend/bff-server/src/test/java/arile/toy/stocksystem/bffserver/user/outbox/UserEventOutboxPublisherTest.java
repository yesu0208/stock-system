package arile.toy.stocksystem.bffserver.user.outbox;

import arile.toy.stocksystem.bffserver.user.event.UserCreatedEvent;
import arile.toy.stocksystem.bffserver.user.event.publisher.UserCreatedEventPublisher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.*;

/** 회원가입 이벤트 outbox 발행 */
@DisplayName("[Outbox] 회원가입 이벤트 outbox 발행 테스트")
@ExtendWith(MockitoExtension.class)
class UserEventOutboxPublisherTest {

    @InjectMocks private UserEventOutboxPublisher sut;

    @Mock private UserEventOutboxRepository repository;
    @Mock private UserCreatedEventPublisher userCreatedEventPublisher;

    @DisplayName("미발행 이벤트를 순서대로 발행하고 발행 완료로 표시한다")
    @Test
    void givenUnpublished_whenPublishing_thenPublishesAndMarks() {
        UserEventOutboxEntity first = UserEventOutboxEntity.userCreated("u1");
        UserEventOutboxEntity second = UserEventOutboxEntity.userCreated("u2");
        given(repository.lockUnpublished()).willReturn(List.of(first, second));

        sut.publishPending();

        then(userCreatedEventPublisher).should().publishUserCreatedEvent(UserCreatedEvent.of("u1"));
        then(userCreatedEventPublisher).should().publishUserCreatedEvent(UserCreatedEvent.of("u2"));
        assertThat(first.isPublished()).isTrue();
        assertThat(second.isPublished()).isTrue();
        assertThat(first.getPublishedDateTime()).isNotNull();
    }

    @DisplayName("발행이 실패하면 그 건부터는 미발행으로 두고 다음 주기에 다시 시도한다")
    @Test
    void givenPublishFails_whenPublishing_thenStopsAndKeepsRest() {
        UserEventOutboxEntity first = UserEventOutboxEntity.userCreated("u1");
        UserEventOutboxEntity second = UserEventOutboxEntity.userCreated("u2");
        given(repository.lockUnpublished()).willReturn(List.of(first, second));
        willThrow(new IllegalStateException("redis down"))
                .given(userCreatedEventPublisher).publishUserCreatedEvent(UserCreatedEvent.of("u1"));

        sut.publishPending();

        assertThat(first.isPublished()).isFalse();
        assertThat(second.isPublished()).isFalse();
        then(userCreatedEventPublisher).should(never()).publishUserCreatedEvent(UserCreatedEvent.of("u2"));
    }

    @DisplayName("미발행 이벤트가 없으면 아무것도 하지 않는다")
    @Test
    void givenNothing_whenPublishing_thenDoesNothing() {
        given(repository.lockUnpublished()).willReturn(List.of());

        sut.publishPending();

        then(userCreatedEventPublisher).shouldHaveNoInteractions();
    }
}
