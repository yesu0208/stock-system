import type { LeverageRatio } from './autoOrder'

// bff GET /api/v1/users/liquidations (LiquidationHistoryItem)
export interface LiquidationHistoryItem {
    liquidationId: number
    stockCode: string
    leverageRatio: LeverageRatio
    liquidatedQuantity: number
    settlementPrice: number
    proceeds: number
    repaidLoanAmount: number
    shortfall: number
    liquidatedAt: string
}

export interface LiquidationHistoryResponse {
    items: LiquidationHistoryItem[]
    hasNext: boolean
}
