import instance from './axios'
import type { AlertDirection } from '../types/alert'

/**
 * 알림 등록/해지
 * 모든 API 모듈이 axios.ts 인스턴스 하나를 씀 (토큰 재발급·실패 처리를 한 곳에서)
 */

export interface AlertRequest {
    stockCode: string
    direction: AlertDirection
    triggerPrice: number
}

export interface AlertResponse extends AlertRequest {
    username: string
}

export async function createAlert(req: AlertRequest): Promise<AlertResponse> {
    const res = await instance.post<AlertResponse>('/alerts', req)
    return res.data
}

export async function cancelAlert(alertId: number, stockCode: string): Promise<void> {
    await instance.post('/alerts/cancel', { alertId, stockCode })
}
