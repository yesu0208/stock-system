-- 2단계 인증(TOTP): 사용자별 OTP 비밀값과 켜짐 여부
--  secret_cipher 는 AES-256-GCM 암호문 ('v1:' + base64), 등록을 시작했지만 아직 켜지 않은 상태는 enabled = 0
CREATE TABLE `user_totp` (
    `username`          varchar(255) NOT NULL,
    `secret_cipher`     varchar(255) NOT NULL,
    `enabled`           bit(1)       NOT NULL,
    `created_date_time` datetime(6)  NOT NULL,
    `updated_date_time` datetime(6)  NOT NULL,
    PRIMARY KEY (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 2단계 인증 복구 코드: 원문은 저장하지 않고 SHA-256 해시만, 한 번 쓰면 used_at 기록
CREATE TABLE `user_totp_recovery_codes` (
    `recovery_code_id`  bigint       NOT NULL AUTO_INCREMENT,
    `username`          varchar(255) NOT NULL,
    `code_hash`         varchar(64)  NOT NULL,
    `used_at`           datetime(6)  DEFAULT NULL,
    `created_date_time` datetime(6)  NOT NULL,
    PRIMARY KEY (`recovery_code_id`),
    KEY `idx_user_totp_recovery_codes_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
