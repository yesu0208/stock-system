-- 현금 원장 + 체결별 정산 내역 + 수량 불변식 CHECK

-- 현금 원장 (추가만, 수정·삭제 없음): 잔고를 바꾸는 모든 트랜잭션이 같은 트랜잭션으로 기록
-- 대사: 사용자별 SUM(amount) == user_accounts.balance (원장 도입 이전 계좌는 INITIAL 줄이 없어 차이가 날 수 있음)
CREATE TABLE `cash_ledger` (
    `ledger_id`     bigint       NOT NULL AUTO_INCREMENT,
    `username`      varchar(255) NOT NULL,
    `ref_type`      enum('INITIAL','TRADE','FEE','TAX','INTEREST','LIQUIDATION') NOT NULL,
    `ref_id`        varchar(100) NOT NULL,
    `amount`        bigint       NOT NULL,
    `balance_after` bigint       NOT NULL,
    `created_at`    datetime(6)  NOT NULL,
    PRIMARY KEY (`ledger_id`),
    UNIQUE KEY `uk_cash_ledger_ref` (`username`, `ref_type`, `ref_id`),
    KEY `idx_cash_ledger_username_id` (`username`, `ledger_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 체결별 정산 내역 (수수료·세금·실현손익). 기존 행은 NULL
ALTER TABLE `applied_trades`
    ADD COLUMN `username`     varchar(255) DEFAULT NULL,
    ADD COLUMN `trade_type`   varchar(10)  DEFAULT NULL,
    ADD COLUMN `trade_amount` bigint       DEFAULT NULL,
    ADD COLUMN `fee`          bigint       DEFAULT NULL,
    ADD COLUMN `tax`          bigint       DEFAULT NULL,
    ADD COLUMN `realized_pnl` bigint       DEFAULT NULL;

-- 수량 불변식: 어긋난 기존 행을 먼저 바로잡은 뒤 CHECK (MySQL 8.0.16+ 에서 강제)
UPDATE `leverage_positions`
SET `available_quantity` = LEAST(GREATEST(`available_quantity`, 0), `quantity`)
WHERE `available_quantity` < 0 OR `available_quantity` > `quantity`;

ALTER TABLE `leverage_positions`
    ADD CONSTRAINT `chk_leverage_positions_quantity`
        CHECK (`quantity` >= 0 AND `available_quantity` >= 0 AND `available_quantity` <= `quantity`);

ALTER TABLE `user_stocks`
    ADD CONSTRAINT `chk_user_stocks_quantity` CHECK (`quantity` >= 0);
