-- 레버리지 수량 예약·환불·무효화 요청 결과 (requestId 멱등)
-- 현금·현물 수량은 Redis Lua 가 결과를 기억하고, DB 로 처리하는 레버리지 수량만 여기에 같은 트랜잭션으로 기록
CREATE TABLE `processed_requests` (
    `request_id`   varchar(150) NOT NULL,
    `result`       bit(1)       NOT NULL,
    `processed_at` datetime(6)  NOT NULL,
    PRIMARY KEY (`request_id`),
    KEY `idx_processed_requests_processed_at` (`processed_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
