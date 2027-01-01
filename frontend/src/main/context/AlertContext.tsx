import { createContext, useCallback, useContext, useEffect, useState } from 'react'
import type { ReactNode } from 'react'
import { useRealtime } from './RealtimeContext'
import { stockNameMap } from '../data/stocks'
import { useMsg } from './MsgContext'
import { createAlert, cancelAlert as cancelAlertApi } from '../../api/alert'
import type {
    AlertResponseMessage,
    AlertFiredResponse,
    AlertDirection,
    AlertResultResponse,
    AlertCancelResultResponse,
} from '../../types/alert'

interface ActionResult {
    success: boolean
    message: string
}

interface AlertContextValue {
    alerts: AlertResponseMessage[]
    lastFired: AlertFiredResponse | null
    registerAlert: (stockCode: string, triggerPrice: number, direction: AlertDirection) => Promise<ActionResult>
    cancelAlert: (alertId: number, stockCode: string) => Promise<ActionResult>
    getAlertsBySymbol: (stockCode: string) => AlertResponseMessage[]
}

const AlertContext = createContext<AlertContextValue | null>(null)

export function AlertProvider({ children }: { children: ReactNode }) {
    const [alerts, setAlerts] = useState<AlertResponseMessage[]>([])
    const [lastFired, setLastFired] = useState<AlertFiredResponse | null>(null)
    const { subscribeDestination } = useRealtime()
    const { info, success, error } = useMsg()

    useEffect(() => {
        const unsubList = subscribeDestination('/user/sub/alert', (data: AlertResponseMessage[]) => {
            setAlerts(data)
        })

        const unsubFired = subscribeDestination('/user/sub/alert/fired', (data: AlertFiredResponse) => {
            setLastFired(data)
            const directionText = data.direction === 'ABOVE' ? '이상' : '이하'
            const stockName = stockNameMap[data.stockCode] ?? data.stockCode
            info(
                `[${stockName}] 현재 ` +
                `${data.triggerPrice.toLocaleString()}원 ${directionText}입니다.`
            )
        })

        // 등록·해지 요청은 접수만 바로 응답하고, 실제 결과는 stock-server 처리 뒤 여기로 옴
        const unsubResult = subscribeDestination('/user/sub/alert/result', (data: AlertResultResponse) => {
            const stockName = stockNameMap[data.stockCode] ?? data.stockCode
            if (data.responseType === 'SUCCESS') {
                success(`[${stockName}] 알림이 등록되었습니다.`)
            } else {
                error(`알림 등록 실패: ${data.errorMessage ?? '알 수 없는 오류'}`)
            }
        })

        const unsubCancel = subscribeDestination('/user/sub/alert/cancel', (data: AlertCancelResultResponse) => {
            const stockName = stockNameMap[data.stockCode] ?? data.stockCode
            if (data.responseType === 'SUCCESS') {
                success(`[${stockName}] 알림이 해지되었습니다.`)
            } else {
                error(`알림 해지 실패: ${data.errorMessage ?? '알 수 없는 오류'}`)
            }
        })

        return () => {
            unsubList()
            unsubFired()
            unsubResult()
            unsubCancel()
        }
    }, [subscribeDestination, info, success, error])

    const registerAlert = useCallback(
        async (stockCode: string, triggerPrice: number, direction: AlertDirection): Promise<ActionResult> => {
            try {
                await createAlert({ stockCode, direction, triggerPrice })
                // 결과 알림은 /user/sub/alert/result 에서 띄움 (여기서는 접수만 된 상태)
                return { success: true, message: '알림 등록을 요청했습니다.' }
            } catch (e: any) {
                const msg = e.response?.data?.message ?? '알림 등록에 실패했습니다.'
                error(msg)
                return { success: false, message: msg }
            }
        },
        [error]
    )

    const cancelAlert = useCallback(
        async (alertId: number, stockCode: string): Promise<ActionResult> => {
            try {
                await cancelAlertApi(alertId, stockCode)
                // 결과 알림은 /user/sub/alert/cancel 에서 띄움 (여기서는 접수만 된 상태)
                return { success: true, message: '알림 해지를 요청했습니다.' }
            } catch (e: any) {
                const msg = e.response?.data?.message ?? '알림 해지에 실패했습니다.'
                error(msg)
                return { success: false, message: msg }
            }
        },
        [error]
    )

    const getAlertsBySymbol = useCallback(
        (stockCode: string) => alerts.filter(a => a.stockCode === stockCode),
        [alerts]
    )

    return (
        <AlertContext.Provider value={{ alerts, lastFired, registerAlert, cancelAlert, getAlertsBySymbol }}>
            {children}
        </AlertContext.Provider>
    )
}

export function useAlert() {
    const ctx = useContext(AlertContext)
    if (!ctx) throw new Error('useAlert는 AlertProvider 내부에서만 사용할 수 있습니다.')
    return ctx
}
