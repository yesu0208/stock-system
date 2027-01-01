import { useEffect } from 'react'
import { useRealtime } from '../context/RealtimeContext'
import { useMsg } from '../context/MsgContext'
import { stockNameMap } from '../data/stocks'
import type { LeverageRatio } from '../../types/autoOrder'
import type { LiquidationEventMessage, MarginCallEventMessage } from '../../types/leverageEvent'

// 표기는 내 계좌 창(MyAccountModal)의 배율 표기와 같음
const LEVERAGE_LABEL: Record<LeverageRatio, string> = {
    SPOT: '현금',
    X1_5: '1.5x',
    X2: '2x',
    X2_5: '2.5x',
}

function positionLabel(stockCode: string, leverageRatio: LeverageRatio): string {
    const stockName = stockNameMap[stockCode] ?? stockCode
    return `[${stockName}] ${LEVERAGE_LABEL[leverageRatio] ?? leverageRatio} 포지션`
}

/**
 * 레버리지 배치(20:10) 결과 알림 2종을 구독
 * - /user/sub/margincall: 마진콜 발생·해소, 반대매매 예정
 * - /user/sub/liquidation: 반대매매(강제 청산) 완료
 * 바뀐 잔고·배지는 account-server 가 계좌 갱신을 알려 /user/sub/account 로 다시 옴
 */
export default function LeverageEventsListener() {
    const { subscribeDestination } = useRealtime()
    const { success, error, info } = useMsg()

    useEffect(() => {
        return subscribeDestination('/user/sub/margincall', (data: MarginCallEventMessage) => {
            const label = positionLabel(data.stockCode, data.leverageRatio)
            // 문구는 기존 알림과 같은 "[종목명] …되었습니다." 한 문장 (마진콜 기준·유예는 도움말 '신용 주문'에 적음)
            switch (data.status) {
                case 'MARGIN_CALL':
                    error(`${label} 담보비율이 140% 미만으로 떨어져 마진콜이 발생했습니다.`)
                    break
                case 'LIQUIDATION_PENDING':
                    error(`${label} 담보비율이 회복되지 않아 반대매매가 진행됩니다.`)
                    break
                case 'NORMAL':
                    success(`${label} 담보비율이 회복되어 마진콜이 해소되었습니다.`)
                    break
                default:
                    info(`${label} 담보 상태가 변경되었습니다.`)
            }
        })
    }, [subscribeDestination, success, error, info])

    useEffect(() => {
        return subscribeDestination('/user/sub/liquidation', (data: LiquidationEventMessage) => {
            const label = positionLabel(data.stockCode, data.leverageRatio)
            const quantity = data.liquidatedQuantity.toLocaleString()
            const price = data.settlementPrice.toLocaleString()
            error(data.shortfall > 0
                ? `${label} ${quantity}주가 ${price}원에 반대매매되었으며, 부족한 ${data.shortfall.toLocaleString()}원은 현금에서 차감되었습니다.`
                : `${label} ${quantity}주가 ${price}원에 반대매매되었습니다.`)
        })
    }, [subscribeDestination, error])

    return null
}
