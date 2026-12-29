-- 환불·무효화할 예약이 잡힌 시각: account-server 가 마지막 정산 시각과 비교해 정산 이전 예약이면 잔고를 건드리지 않음
ALTER TABLE `account_command_outbox`
    ADD COLUMN `reserved_at` datetime(6) DEFAULT NULL AFTER `quantity`;
