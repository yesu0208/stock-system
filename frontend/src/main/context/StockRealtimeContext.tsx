import { createContext, useContext, useEffect, useMemo, useRef, useState } from 'react'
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

/**
 * 체결가·호가 컨텍스트 분리 + 한 프레임에 한 번 반영
 * (하나의 value 객체로 두면 틱마다 새로 생겨, 체결가만 바뀌어도 호가창·주문 패널·고급 주문까지 전부 다시 그림)
 *  - 체결가(StockPriceContext)·호가(StockOrderbookContext)를 따로 제공 → 필요한 쪽만 다시 그림
 *  - 틱은 ref 에 모아 두고 requestAnimationFrame 으로 프레임마다 마지막 값만 반영 (숨은 탭에서는 쌓이지 않음)
 */
interface StockPriceContextValue {
    priceTick: TradePriceTickMessage | null
    connected: boolean
}

interface StockOrderbookContextValue {
    orderbook: OrderBookData | null
    connected: boolean
}

const StockPriceContext = createContext<StockPriceContextValue | null>(null)
const StockOrderbookContext = createContext<StockOrderbookContextValue | null>(null)

export function StockRealtimeProvider({ children }: { children: ReactNode }) {
    const { selectedStock } = useStock()
    const { subscribeStock, connected } = useRealtime()

    const [priceTick, setPriceTick] = useState<TradePriceTickMessage | null>(null)
    const [orderbook, setOrderbook] = useState<OrderBookData | null>(null)

    // 다음 프레임에 반영할 마지막 값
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

    const priceValue = useMemo(() => ({ priceTick, connected }), [priceTick, connected])
    const orderbookValue = useMemo(() => ({ orderbook, connected }), [orderbook, connected])

    return (
        <StockPriceContext.Provider value={priceValue}>
            <StockOrderbookContext.Provider value={orderbookValue}>
                {children}
            </StockOrderbookContext.Provider>
        </StockPriceContext.Provider>
    )
}

/** 체결가만 필요할 때 (호가가 바뀌어도 다시 그리지 않음) */
// eslint-disable-next-line react-refresh/only-export-components -- 프로젝트의 다른 컨텍스트와 같이 훅을 함께 내보냄
export function useStockPriceTick() {
    const ctx = useContext(StockPriceContext)
    if (!ctx) throw new Error('useStockPriceTick은 StockRealtimeProvider 내부에서만 사용할 수 있습니다.')
    return ctx
}

/** 호가만 필요할 때 (체결가가 바뀌어도 다시 그리지 않음) */
// eslint-disable-next-line react-refresh/only-export-components -- 프로젝트의 다른 컨텍스트와 같이 훅을 함께 내보냄
export function useStockOrderbook() {
    const ctx = useContext(StockOrderbookContext)
    if (!ctx) throw new Error('useStockOrderbook은 StockRealtimeProvider 내부에서만 사용할 수 있습니다.')
    return ctx
}

/** 체결가·호가가 모두 필요할 때 (둘 중 하나만 바뀌어도 다시 그림) */
export function useStockRealtime(): StockRealtimeContextValue {
    const price = useContext(StockPriceContext)
    const book = useContext(StockOrderbookContext)
    if (!price || !book) throw new Error('useStockRealtime은 StockRealtimeProvider 내부에서만 사용할 수 있습니다.')
    return { priceTick: price.priceTick, orderbook: book.orderbook, connected: price.connected }
}
