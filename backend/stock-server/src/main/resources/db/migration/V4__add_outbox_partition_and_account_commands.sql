-- 주문 요청 ID, 체결 outbox 그룹 분리, account 명령 outbox

-- 체결 outbox 를 만든 서버 그룹(A/B)이 직접 발행 → 두 서버가 같은 행을 중복 발행하지 않고, 종목별 순서도 유지
ALTER TABLE `trade_outbox_events` ADD COLUMN `publisher_group` varchar(10) DEFAULT NULL;
CREATE INDEX `idx_trade_outbox_events_status_group_id` ON `trade_outbox_events` (`status`, `publisher_group`, `outbox_id`);

-- 사용자 주문 요청 ID (FIX ClOrdID 와 같은 역할): 같은 요청이 다시 와도 주문은 하나만
-- 트리거로 생긴 주문(자동주문·OTOCO 등)은 NULL (MySQL 유니크 인덱스는 NULL 을 여러 개 허용)
ALTER TABLE `orders` ADD COLUMN `client_order_id` varchar(64) DEFAULT NULL;
CREATE UNIQUE INDEX `uk_orders_username_client_order_id` ON `orders` (`username`, `client_order_id`);

-- account-server 로 보낼 환불·무효화 명령 (트랜잭션과 함께 기록 → 커밋 후 전송, requestId 로 멱등)
CREATE TABLE `account_command_outbox` (
    `account_command_id` bigint       NOT NULL AUTO_INCREMENT,
    `request_id`         varchar(150) NOT NULL,
    `command_type`       enum('REFUND_CASH','REFUND_STOCK','REFUND_LEVERAGE_STOCK','VOID_CASH','VOID_STOCK','VOID_LEVERAGE_STOCK') NOT NULL,
    `username`           varchar(255) NOT NULL,
    `stock_code`         varchar(255) DEFAULT NULL,
    `leverage_ratio`     varchar(20)  DEFAULT NULL,
    `amount`             bigint       DEFAULT NULL,
    `quantity`           int          DEFAULT NULL,
    `status`             enum('PENDING','DONE','FAILED') NOT NULL,
    `attempts`           int          NOT NULL,
    `last_error`         varchar(500) DEFAULT NULL,
    `next_attempt_at`    datetime(6)  NOT NULL,
    `created_date_time`  datetime(6)  NOT NULL,
    `updated_date_time`  datetime(6)  NOT NULL,
    PRIMARY KEY (`account_command_id`),
    UNIQUE KEY `uk_account_command_request_id` (`request_id`),
    KEY `idx_account_command_status_next` (`status`, `next_attempt_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
