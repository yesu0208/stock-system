import api from './axios'
import type { OrderResponse, OrderType, LeverageRatio, OrderExecutionType } from '../types/order'

export interface PlaceOrderRequest {
    stockCode: string
    orderType: OrderType
    orderPrice: number
    orderQuantity: number
    leverageRatio: LeverageRatio | null
    orderExecutionType: OrderExecutionType
    /** 주문 요청 ID: 같은 값으로 다시 보내도 주문은 하나만 생김 */
    clientOrderId?: string
}

export async function placeOrder(req: PlaceOrderRequest): Promise<OrderResponse> {
    // 주문 요청 ID 를 Idempotency-Key 로도 보냄 (서버는 둘이 다르면 400)
    const headers = req.clientOrderId ? { 'Idempotency-Key': req.clientOrderId } : undefined
    const res = await api.post<OrderResponse>('/orders', req, { headers })
    return res.data
}
