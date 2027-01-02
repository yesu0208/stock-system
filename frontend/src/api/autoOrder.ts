import api from './axios'
import type { AutoOrderResponse } from '../types/autoOrder'
import type { LeverageRatio } from '../types/order'

export interface PlaceAutoOrderRequest {
    stockCode: string
    autoOrderType: 'BUY' | 'SELL'
    triggerPrice: number
    orderPrice: number
    orderQuantity: number
    leverageRatio: LeverageRatio | null
}

/** requestId: 화면이 정한 요청 ID (같은 값으로 다시 보내면 서버가 처음 응답을 돌려줌) */
export async function placeAutoOrder(req: PlaceAutoOrderRequest, requestId?: string): Promise<AutoOrderResponse> {
    const headers = requestId ? { 'Idempotency-Key': requestId } : undefined
    const res = await api.post<AutoOrderResponse>('/auto-orders', req, { headers })
    return res.data
}
