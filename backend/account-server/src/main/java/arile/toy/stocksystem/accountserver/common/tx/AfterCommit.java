package arile.toy.stocksystem.accountserver.common.tx;

import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 트랜잭션이 커밋된 뒤에만 실행할 부가 작업 (알림 등). 트랜잭션 밖이면 바로 실행.
 * 실패해도 커밋된 결과를 되돌릴 수 없으므로 로그만 남긴다.
 */
@Slf4j
public final class AfterCommit {

    private AfterCommit() {
    }

    public static void run(String description, Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            runSafely(description, action);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                runSafely(description, action);
            }
        });
    }

    private static void runSafely(String description, Runnable action) {
        try {
            action.run();
        } catch (Exception e) {
            log.error("After-commit action failed: {}", description, e);
        }
    }
}
