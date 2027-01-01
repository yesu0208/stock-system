package arile.toy.stocksystem.accountserver.common.tx;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class AfterCommitTest {

    @AfterEach
    void clear() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("트랜잭션 밖이면 바로 실행한다")
    void outsideTransaction_runsNow() {
        List<String> calls = new ArrayList<>();

        AfterCommit.run("test", () -> calls.add("run"));

        assertThat(calls).containsExactly("run");
    }

    @Test
    @DisplayName("트랜잭션 안이면 커밋된 뒤에만 실행하고, 롤백되면 실행하지 않는다")
    void insideTransaction_runsOnlyAfterCommit() {
        List<String> calls = new ArrayList<>();
        TransactionSynchronizationManager.initSynchronization();

        AfterCommit.run("test", () -> calls.add("run"));
        assertThat(calls).isEmpty();

        List<TransactionSynchronization> registered = TransactionSynchronizationManager.getSynchronizations();
        registered.forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        assertThat(calls).isEmpty();

        registered.forEach(TransactionSynchronization::afterCommit);
        assertThat(calls).containsExactly("run");
    }

    @Test
    @DisplayName("실행 중 예외가 나도 밖으로 던지지 않는다 (이미 커밋된 결과는 되돌릴 수 없으므로)")
    void actionFails_doesNotThrow() {
        assertThatCode(() -> AfterCommit.run("test", () -> {
            throw new IllegalStateException("boom");
        })).doesNotThrowAnyException();
    }
}
