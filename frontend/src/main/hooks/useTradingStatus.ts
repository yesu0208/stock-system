import { useEffect, useState } from 'react'
import { getTradingStatus, type TradingStatusResponse } from '../../api/trading'

const POLL_MS = 15_000

/**
 * 종목 거래 상태 — 15초마다 조회 (탭이 안 보이면 건너뜀)
 * 조회가 실패하면 마지막 값을 그대로 둠 (최종 판단은 주문 때 서버가 다시 함)
 * 종목이 바뀐 직후에는 새 종목 값을 받을 때까지 null
 */
export function useTradingStatus(stockCode: string): TradingStatusResponse | null {
    const [state, setState] = useState<{ code: string; value: TradingStatusResponse } | null>(null)

    useEffect(() => {
        let cancelled = false

        const load = () => {
            if (document.visibilityState !== 'visible') return
            getTradingStatus(stockCode)
                .then((value) => {
                    if (!cancelled) setState({ code: stockCode, value })
                })
                .catch(() => {
                    // 마지막 값 유지
                })
        }

        load()
        const id = setInterval(load, POLL_MS)
        return () => {
            cancelled = true
            clearInterval(id)
        }
    }, [stockCode])

    return state && state.code === stockCode ? state.value : null
}
