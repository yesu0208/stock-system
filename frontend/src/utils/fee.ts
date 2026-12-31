// 요율은 서버(GET /trading/cost-rates, TradingCosts)와 같은 값을 받아 씀 (받기 전에는 아래 기본값)
// 원 미만은 서버처럼 절사(내림)
export let FEE_RATE = 0.00015;
export let TAX_RATE = 0.0020;

/** 서버에서 받은 요율로 바꿈 (TradePage 진입 때 한 번) */
export function setCostRates(feeRate: number, sellTaxRate: number): void {
    if (Number.isFinite(feeRate) && feeRate >= 0 && feeRate < 0.01) FEE_RATE = feeRate;
    if (Number.isFinite(sellTaxRate) && sellTaxRate >= 0 && sellTaxRate < 0.05) TAX_RATE = sellTaxRate;
}

/** 부동소수 오차로 1원 덜 나오지 않게 아주 작은 값을 더해 내림 */
function floorWon(value: number): number {
    return Math.floor(value + 1e-9);
}

export function calculateFee(amount: number): number {
    if (amount <= 0) return 0;
    return floorWon(amount * FEE_RATE);
}

export function calculateTax(amount: number): number {
    if (amount <= 0) return 0;
    return floorWon(amount * TAX_RATE);
}

/** 지금 이 금액어치를 매도한다면 나갈 수수료+거래세 합계 */
export function calculateSellCost(amount: number): number {
    return calculateFee(amount) + calculateTax(amount);
}

/** 손익분기매입금액 = 매입원금액 / (1 - 매도수수료율 - 거래세율) */
export function calculateBreakevenAmount(costAmount: number): number {
    if (costAmount <= 0) return 0;
    return Math.round(costAmount / (1 - FEE_RATE - TAX_RATE));
}
