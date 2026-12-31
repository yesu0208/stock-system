-- 장 마감 뒤 배치 단계 기록: 정산(SETTLE) → 레버리지 이자·청산(LEVERAGE) → 수익률·등급(RANK)
-- 앞 단계가 DONE 이어야 다음 단계를 실행하고, 실패(FAILED)하면 5분마다 다시 시도
CREATE TABLE `batch_runs` (
    `batch_run_id` bigint       NOT NULL AUTO_INCREMENT,
    `run_date`     date         NOT NULL,
    `step`         enum('LEVERAGE','RANK','SETTLE') NOT NULL,
    `status`       enum('DONE','FAILED','RUNNING') NOT NULL,
    `started_at`   datetime(6)  NOT NULL,
    `finished_at`  datetime(6)  DEFAULT NULL,
    `message`      varchar(500) DEFAULT NULL,
    PRIMARY KEY (`batch_run_id`),
    UNIQUE KEY `uk_batch_runs_date_step` (`run_date`, `step`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
