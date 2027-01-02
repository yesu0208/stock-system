import axios from 'axios'
import type { AxiosError, AxiosRequestConfig, AxiosResponse } from 'axios'
import { tokenStorage } from '../utils/token'
import { disconnectStomp } from './stompClient'
import { refreshAccessTokenOnce } from './tokenRefresh'
// import { reconnectStomp } from './stompClient'

interface CustomAxiosRequestConfig extends AxiosRequestConfig {
    _retry?: boolean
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

    return config
})

instance.interceptors.response.use(
    (response: AxiosResponse) => response,
    async (error: AxiosError) => {
        const originalRequest = error.config as CustomAxiosRequestConfig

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
