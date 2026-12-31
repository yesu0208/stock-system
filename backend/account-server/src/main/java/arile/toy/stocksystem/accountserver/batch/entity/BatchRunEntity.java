package arile.toy.stocksystem.accountserver.batch.entity;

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
import java.time.LocalDate;

/** 날짜·단계별 배치 실행 기록 (V5__add_batch_runs.sql) */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "batch_runs",
        uniqueConstraints = @UniqueConstraint(name = "uk_batch_runs_date_step", columnNames = {"runDate", "step"}))
public class BatchRunEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long batchRunId;

    @Column(nullable = false)
    private LocalDate runDate;

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private BatchStep step;

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private BatchStatus status;

    @Column(nullable = false)
    private Instant startedAt;

    private Instant finishedAt;

    @Column(length = 500)
    private String message;

    public static BatchRunEntity running(LocalDate runDate, BatchStep step, Instant now) {
        BatchRunEntity entity = new BatchRunEntity();
        entity.runDate = runDate;
        entity.step = step;
        entity.restart(now);
        return entity;
    }

    public void restart(Instant now) {
        this.status = BatchStatus.RUNNING;
        this.startedAt = now;
        this.finishedAt = null;
        this.message = null;
    }

    public void finish(BatchStatus status, Instant now, String message) {
        this.status = status;
        this.finishedAt = now;
        this.message = message == null ? null : message.substring(0, Math.min(500, message.length()));
    }
}
