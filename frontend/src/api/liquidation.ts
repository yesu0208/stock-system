import instance from './axios'
import type { LiquidationHistoryResponse } from '../types/liquidation'

// 강제 청산(반대매매) 내역, 최신순
export async function getLiquidationHistory(page: number, size: number): Promise<LiquidationHistoryResponse> {
    const res = await instance.get<LiquidationHistoryResponse>('/users/liquidations', {
        params: { page, size },
    })
    return res.data
}
