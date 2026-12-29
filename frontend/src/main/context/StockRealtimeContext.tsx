import { createContext, useContext, useEffect, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import { useRealtime } from './RealtimeContext'
import { useStock } from './StockContext'
import type { TradePriceTickMessage } from '../../types/tradePriceTickMessage'
import type { BidAskPriceTickMessage } from '../../types/bidAskPriceTickMessage'

interface OrderBookData {
    asks: { price: number; quantity: number }[]
    bids: { price: number; quantity: number }[]
}

interface StockRealtimeContextValue {
    priceTick: TradePriceTickMessage | null
    orderbook: OrderBookData | null
    connected: boolean
}

const StockRealtimeContext = createContext<StockRealtimeContextValue | null>(null)

export function StockRealtimeProvider({ children }: { children: ReactNode }) {
    const { selectedStock } = useStock()
    const { subscribeStock, connected } = useRealtime()

    const [priceTick, setPriceTick] = useState<TradePriceTickMessage | null>(null)
    const [orderbook, setOrderbook] = useState<OrderBookData | null>(null)

    // 틱은 ref 에 모아 두고 requestAnimationFrame 으로 프레임마다 마지막 값만 반영 (숨은 탭에서는 쌓이지 않음)
    const pendingPriceRef = useRef<TradePriceTickMessage | null>(null)
    const pendingOrderbookRef = useRef<OrderBookData | null>(null)
    const frameRef = useRef<number | null>(null)

    const [appliedCode, setAppliedCode] = useState(selectedStock.code)
    if (appliedCode !== selectedStock.code) {
        setAppliedCode(selectedStock.code)
        setPriceTick(null)
        setOrderbook(null)
    }

    useEffect(() => {
        const flush = () => {
            frameRef.current = null
            if (pendingPriceRef.current) {
                setPriceTick(pendingPriceRef.current)
                pendingPriceRef.current = null
            }
            if (pendingOrderbookRef.current) {
                setOrderbook(pendingOrderbookRef.current)
                pendingOrderbookRef.current = null
            }
        }
        const schedule = () => {
            if (frameRef.current == null) {
                frameRef.current = window.requestAnimationFrame(flush)
            }
        }

        const unsubscribe = subscribeStock(selectedStock.code, (tick: any) => {
            if (tick.tickMessageType === 'TRADEPRICE') {
                pendingPriceRef.current = tick as TradePriceTickMessage
                schedule()
            }
            if (tick.tickMessageType === 'BIDASKPRICE') {
                const msg = tick as BidAskPriceTickMessage
                pendingOrderbookRef.current = { asks: msg.asks ?? [], bids: msg.bids ?? [] }
                schedule()
            }
        })

        return () => {
            unsubscribe()
            // 종목이 바뀌면 이전 종목의 반영 대기 값을 버림
            if (frameRef.current != null) {
                window.cancelAnimationFrame(frameRef.current)
                frameRef.current = null
            }
            pendingPriceRef.current = null
            pendingOrderbookRef.current = null
        }
    }, [selectedStock.code, subscribeStock])

    return (
        <StockRealtimeContext.Provider value={{ priceTick, orderbook, connected }}>
            {children}
        </StockRealtimeContext.Provider>
    )
}

export function useStockRealtime() {
    const ctx = useContext(StockRealtimeContext)
    if (!ctx) throw new Error('useStockRealtime은 StockRealtimeProvider 내부에서만 사용할 수 있습니다.')
    return ctx
}
