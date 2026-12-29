import { Client } from '@stomp/stompjs'
import SockJS from 'sockjs-client'
import { tokenStorage } from '../utils/token'
import instance from './axios'
import type {UserDto} from "../types/user.ts"; // refresh 트리거용 HTTP 요청

let stockClient: Client | null = null
let orderClient: Client | null = null

// -----------------------------
// 내부 공통 함수
// -----------------------------
function createClient(endpoint: string, debugLabel: string): Client {
    const token = tokenStorage.get()

    const client = new Client({
        webSocketFactory: () =>
            new SockJS(`${import.meta.env.VITE_WS_BASE_URL}${endpoint}`),
        connectHeaders: token
            ? { Authorization: `Bearer ${token}` }
            : {}, // 토큰 없으면 익명 연결 (백엔드가 /sub/market/main 등 공개 채널만 허용)
        // STOMP 프레임 로그는 개발 모드에서만 (운영 콘솔에 틱마다 찍히지 않게)
        debug: import.meta.env.DEV ? (str) => console.log(`[${debugLabel}]`, str) : () => {},
        reconnectDelay: 5000,
    })

    client.onStompError = async () => {
        console.log(`[${debugLabel}] STOMP ERROR → refresh 트리거 시도`)
        try {
            await instance.get<UserDto>('/users/user')
            console.log(`[${debugLabel}] Refresh 성공 → STOMP 재연결`)
            await reconnectStomp()
        } catch (e) {
            console.log(`[${debugLabel}] Refresh 실패 → 로그아웃 상태`)
            await disconnectStomp()
        }
    }

    return client
}

function updateConnectHeaders(client: Client) {
    const token = tokenStorage.get()

    // 토큰이 없으면(로그아웃) 인증 헤더를 지움 (남겨 두면 다음 재연결 때 만료된 토큰으로 CONNECT 함)
    client.connectHeaders = token
        ? { Authorization: `Bearer ${token}` }
        : {}
}

async function reconnectClient(client: Client | null) {
    if (!client) return

    updateConnectHeaders(client)

    if (client.active) {
        await client.deactivate()
    }

    client.activate()
}

// -----------------------------
// 외부 공개 API
// -----------------------------
export function getStockClient(): Client {
    if (!stockClient) {
        stockClient = createClient('/ws-stock', 'STOCK')
    }
    return stockClient
}

export function getOrderClient(): Client {
    if (!orderClient) {
        orderClient = createClient('/ws-order', 'ORDER')
    }
    return orderClient
}

// 토큰 재발급 뒤: 연결은 그대로 두고, 다음 (재)연결 때 쓸 인증 헤더만 갱신
// (CONNECT 때만 토큰을 확인하므로 열린 연결은 계속 쓸 수 있음)
export function updateStompToken() {
    if (stockClient) updateConnectHeaders(stockClient)
    if (orderClient) updateConnectHeaders(orderClient)
}

// 로그인(익명 → 인증) 때 호출: 새 토큰으로 다시 연결
export async function reconnectStomp() {
    await reconnectClient(stockClient)
    await reconnectClient(orderClient)
}

// 로그아웃 시 완전 종료
export async function disconnectStomp() {
    // 참조를 먼저 비운 뒤 종료를 기다림
    // (종료가 끝난 뒤에 비우면 그 사이 getStockClient() 가 종료 중인 클라이언트를 돌려줘,
    //  로그아웃 뒤 익명 재연결이 그 클라이언트를 다시 켜고 새 클라이언트도 생겨 이중 연결이 됨)
    const stock = stockClient
    const order = orderClient
    stockClient = null
    orderClient = null

    if (stock) {
        await stock.deactivate()
    }

    if (order) {
        await order.deactivate()
    }
}