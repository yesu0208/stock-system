// 화면용 종목 거래 상태 (주문을 받는 종목인지·VI·거래 중단)
import api from './axios'

export type TradingStatus = 'NORMAL' | 'VI' | 'HALTED'

export interface TradingStatusResponse {
    stockCode: string
    /** 이 종목의 주문을 서버가 받는지 (stock-groups 설정) */
    tradable: boolean
    /** NORMAL: 정상 / VI: 변동성 완화장치 진행 중 / HALTED: 거래 중단 (관리자 차단·거래소 거래정지) */
    status: TradingStatus
}

export async function getTradingStatus(stockCode: string): Promise<TradingStatusResponse> {
    const res = await api.get<TradingStatusResponse>(`/trading/status/${stockCode}`)
    return res.data
}

/** 거래 비용 요율 (서버 TradingCosts 와 같은 값, 원 미만 절사) */
export interface CostRatesResponse {
    feeRate: number
    sellTaxRate: number
    rounding: 'FLOOR'
}

export async function getCostRates(): Promise<CostRatesResponse> {
    const res = await api.get<CostRatesResponse>('/trading/cost-rates')
    return res.data
}
