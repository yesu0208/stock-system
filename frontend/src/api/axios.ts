import axios, { AxiosHeaders } from 'axios'
import type { AxiosError, AxiosRequestConfig, AxiosResponse, InternalAxiosRequestConfig } from 'axios'
import { tokenStorage } from '../utils/token'
import { disconnectStomp } from './stompClient'
import { refreshAccessTokenOnce } from './tokenRefresh'
import { newRequestId } from '../lib/requestId'
import { stepUpTokenFor } from './stepUpToken'
// import { reconnectStomp } from './stompClient'

interface CustomAxiosRequestConfig extends AxiosRequestConfig {
    _retry?: boolean
    _stepUpTries?: number
}

const instance = axios.create({
    baseURL: import.meta.env.VITE_API_BASE_URL,
    headers: { 'Content-Type': 'application/json' },
    withCredentials: true,
})

// 401 을 받은 요청에 붙어 있던 액세스 토큰
function bearerToken(config: AxiosRequestConfig): string | null {
    const authorization = config.headers?.Authorization
    if (typeof authorization !== 'string' || !authorization.startsWith('Bearer ')) {
        return null
    }
    return authorization.slice('Bearer '.length)
}

const STEP_UP_HEADER = 'X-Step-Up-Token'
// 기억한 토큰으로 한 번, 그것도 거절되면 확인 창으로 받은 토큰으로 한 번
const MAX_STEP_UP_TRIES = 2

function headerValue(config: AxiosRequestConfig, name: string): string | null {
    const headers = config.headers
    const value = headers instanceof AxiosHeaders ? headers.get(name) : headers?.[name]
    return typeof value === 'string' ? value : null
}

const IDEMPOTENCY_HEADER = 'Idempotency-Key'
const WRITE_METHODS = new Set(['post', 'put', 'patch', 'delete'])
// 인증 API: 응답에 토큰·복구 코드·OTP 비밀값이 있어 서버가 저장하지 않으므로 키를 붙이지 않음
const AUTH_PATH = /^(?:https?:\/\/[^/]+)?(?:\/api\/[^/]+)?\/(auth|users)(\/|$)/

/**
 * 변경 요청(POST·PUT·PATCH·DELETE)에 Idempotency-Key 를 붙여, 자동으로 다시 보내도(토큰 재발급·추가 인증 뒤) 서버가 한 번만 처리하게 한다.
 *  - 호출마다 새 키라, 사용자가 다시 눌러 새로 보낸 요청은 막지 않음 → 그런 화면(주문 확인 창)은 화면이 정한 키를 넘김
 *  - 이미 키가 있으면 그대로 둠: 화면이 정한 키 · 토큰 재발급·추가 인증 뒤 같은 요청을 다시 보낼 때
 *  - 파일 업로드(FormData)는 붙이지 않음: 서버가 키를 쓰는 본문은 64KB 까지라 413 이 됨
 */
function attachIdempotencyKey(config: InternalAxiosRequestConfig) {
    if (!WRITE_METHODS.has((config.method ?? 'get').toLowerCase())) return
    if (config.data instanceof FormData) return
    if (AUTH_PATH.test(config.url ?? '')) return
    if (config.headers.has(IDEMPOTENCY_HEADER)) return
    config.headers.set(IDEMPOTENCY_HEADER, newRequestId())
}

let isRefreshing = false
let refreshQueue: {
    resolve: (token: string) => void
    reject: (error: unknown) => void
}[] = []

instance.interceptors.request.use(config => {
    if (!config.url?.includes('/auth/refresh')) {
        const token = tokenStorage.get()

        if (token && token !== "undefined") {
            config.headers = config.headers ?? {}
            config.headers.Authorization = `Bearer ${token}`
        } else {
            if (config.headers) {
                delete config.headers.Authorization
            }
        }
    }

    attachIdempotencyKey(config)

    return config
})

instance.interceptors.response.use(
    (response: AxiosResponse) => response,
    async (error: AxiosError) => {
        const originalRequest = error.config as CustomAxiosRequestConfig

        // 428: 위험한 작업이라 본인 확인이 필요 → 토큰을 받아 같은 요청(같은 Idempotency-Key)을 다시 보냄
        if (
            error.response?.status === 428 &&
            originalRequest &&
            (originalRequest._stepUpTries ?? 0) < MAX_STEP_UP_TRIES
        ) {
            originalRequest._stepUpTries = (originalRequest._stepUpTries ?? 0) + 1
            let stepUpToken: string
            try {
                stepUpToken = await stepUpTokenFor(headerValue(originalRequest, STEP_UP_HEADER))
            } catch {
                return Promise.reject(error)   // 확인 창을 취소하면 원래 428 (문구는 서버가 정함)
            }
            originalRequest.headers = originalRequest.headers ?? {}
            originalRequest.headers[STEP_UP_HEADER] = stepUpToken
            return instance(originalRequest)
        }

        // 일반 요청 401 → refresh 시도
        if (
            error.response?.status === 401 &&
            originalRequest &&
            !originalRequest._retry
        ) {
            originalRequest._retry = true

            if (isRefreshing) {
                return new Promise((resolve, reject) => {
                    refreshQueue.push({
                        resolve: (token: string) => {
                            originalRequest.headers = originalRequest.headers ?? {}
                            originalRequest.headers.Authorization = `Bearer ${token}`
                            resolve(instance(originalRequest))
                        },
                        reject,
                    })
                })
            }

            isRefreshing = true

            try {
                // 다른 탭이 먼저 갱신했으면 그 토큰을 쓰고, 아니면 이 탭이 재발급 (탭·창 전체에서 한 번만)
                const newAccessToken = await refreshAccessTokenOnce(bearerToken(originalRequest))

                // // 🔥 WebSocket 재연결 (새 JWT로 CONNECT)
                // await reconnectStomp()
                // window.location.reload()

                refreshQueue.forEach(p => p.resolve(newAccessToken))
                refreshQueue = []

                originalRequest.headers = originalRequest.headers ?? {}
                originalRequest.headers.Authorization = `Bearer ${newAccessToken}`

                return instance(originalRequest)
            } catch (refreshError) {
                setTimeout(() => {
                    tokenStorage.clear()
                    disconnectStomp() // 여기서 STOMP도 종료
                }, 0) // microtask로 MainLayout가 바로 감지
                refreshQueue.forEach(p => p.reject(refreshError))
                refreshQueue = []

                return Promise.reject(refreshError)
            } finally {
                isRefreshing = false
            }
        }

        return Promise.reject(error)
    }
)

export default instance
