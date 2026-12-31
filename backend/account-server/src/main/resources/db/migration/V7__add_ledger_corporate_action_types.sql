-- 원장 기록 종류 추가
--  CORPORATE_ACTION 액면분할·병합 단주 대금 (+), 수량이 0 이 된 레버리지 포지션의 대출 상환 포함 (±)
--  DIVIDEND         현금 배당 (+, 원천징수 세금은 TAX 로 따로 −)
ALTER TABLE `cash_ledger`
    MODIFY `ref_type` enum('INITIAL','TRADE','FEE','TAX','INTEREST','LIQUIDATION','RESET','CORPORATE_ACTION','DIVIDEND') NOT NULL;
