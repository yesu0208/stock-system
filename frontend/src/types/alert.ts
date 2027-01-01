export type AlertDirection = 'ABOVE' | 'BELOW'

export interface AlertResponseMessage {
    alertId: number
    username: string
    stockCode: string
    direction: AlertDirection
    triggerPrice: number
    registeredTime: string
}

// bff /user/sub/alert/result (AlertResultResponse)
export interface AlertResultResponse {
    responseType: 'SUCCESS' | 'ERROR'
    alertId: number | null
    username: string
    stockCode: string
    direction: AlertDirection
    triggerPrice: number
    registeredTime: string | null
    errorMessage: string | null
}

// bff /user/sub/alert/cancel (AlertCancelResultResponse)
export interface AlertCancelResultResponse {
    responseType: 'SUCCESS' | 'ERROR'
    alertId: number
    username: string
    stockCode: string
    direction: AlertDirection
    triggerPrice: number
    errorMessage: string | null
}

export interface AlertFiredResponse {
    alertId: number
    username: string
    stockCode: string
    direction: AlertDirection
    triggerPrice: number
    currentPrice: number
    firedTime: string
}
