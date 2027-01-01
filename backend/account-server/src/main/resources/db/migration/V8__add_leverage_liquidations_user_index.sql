-- 사용자별 청산 내역을 최신순으로 조회 (GET /internal/leverage/{username}/liquidations)
CREATE INDEX `idx_leverage_liquidations_user_time`
    ON `leverage_liquidations` (`username`, `liquidated_at`, `liquidation_id`);
