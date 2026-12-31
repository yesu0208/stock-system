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
