package arile.toy.stocksystem.bffserver.user.outbox;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@DisplayName("[Job] 사용자 이벤트 outbox 정리 테스트")
class UserEventOutboxCleanupJobTest {

    @Test
    @DisplayName("발행 끝난 지 7일 지난 이벤트를 지운다")
    void cleanUp() {
        UserEventOutboxRepository repository = mock(UserEventOutboxRepository.class);
        UserEventOutboxCleanupJob job = new UserEventOutboxCleanupJob(repository, 7);
        job.clock = Clock.fixed(Instant.parse("2026-12-24T18:30:00Z"), ZoneOffset.UTC);

        job.cleanUp();

        verify(repository).deletePublishedBefore(Instant.parse("2026-12-17T18:30:00Z"));
    }
}
