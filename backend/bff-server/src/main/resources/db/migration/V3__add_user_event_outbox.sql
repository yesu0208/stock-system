-- 회원가입 이벤트 outbox: 회원 저장과 같은 트랜잭션에 기록 → 발행될 때까지 재시도 (계좌 없는 회원 방지)
CREATE TABLE `user_event_outbox` (
    `user_event_id`       bigint       NOT NULL AUTO_INCREMENT,
    `event_type`          varchar(50)  NOT NULL,
    `username`            varchar(255) NOT NULL,
    `published`           bit(1)       NOT NULL,
    `created_date_time`   datetime(6)  NOT NULL,
    `published_date_time` datetime(6)  DEFAULT NULL,
    PRIMARY KEY (`user_event_id`),
    KEY `idx_user_event_outbox_published` (`published`, `user_event_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
