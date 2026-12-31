-- 원장 기록 종류 추가
--  RESET 계좌 초기화: 초기 자금 − 초기화 직전 잔고 (±)
ALTER TABLE `cash_ledger`
    MODIFY `ref_type` enum('INITIAL','TRADE','FEE','TAX','INTEREST','LIQUIDATION','RESET') NOT NULL;
