import type { LeverageRatio } from './autoOrder'
import type { MarginStatus } from './account'

// bff /user/sub/margincall (MarginCallEvent)
export interface MarginCallEventMessage {
    username: string
    stockCode: string
    leverageRatio: LeverageRatio
    status: MarginStatus
    marginRatio: number | null
}

// bff /user/sub/liquidation (LiquidationExecutedEvent)
export interface LiquidationEventMessage {
    username: string
    stockCode: string
    leverageRatio: LeverageRatio
    liquidatedQuantity: number
    settlementPrice: number
    shortfall: number
}
