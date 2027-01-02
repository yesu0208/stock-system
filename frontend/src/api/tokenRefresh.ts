import axios, { isAxiosError } from 'axios'
import { tokenStorage } from '../utils/token'

// 재발급 전용 클라이언트: 공용 인스턴스의 응답 인터셉터(401 → 재발급·로그아웃)를 타지 않게 따로 둠
const refreshClient = axios.create({
    baseURL: import.meta.env.VITE_API_BASE_URL,
    headers: { 'Content-Type': 'application/json' },
    withCredentials: true,
})

// 같은 브라우저의 모든 탭·창이 함께 쓰는 잠금 이름
const REFRESH_LOCK = 'auth-refresh'
// 재발급이 401 이면 다른 탭의 응답이 먼저 저장되기를 기다렸다가 다시 확인하는 시간
const RECHECK_DELAY_MS = 500

const sleep = (ms: number) => new Promise(resolve => setTimeout(resolve, ms))

// 401 을 받은 요청에 붙였던 토큰과 지금 토큰이 다르면 그 사이 다른 탭이 이미 새 토큰을 받은 것
function tokenRefreshedSince(staleToken: string | null): string | null {
    const current = tokenStorage.get()
    if (!current || current === 'undefined' || current === staleToken) {
        return null
    }
    return current
}

async function requestNewAccessToken(): Promise<string> {
    const res = await refreshClient.post<{ accessToken: string }>('/auth/refresh', {})
    tokenStorage.set(res.data.accessToken)
    return res.data.accessToken
}

async function refreshOrReuse(staleToken: string | null): Promise<string> {
    const alreadyRefreshed = tokenRefreshedSince(staleToken)
    if (alreadyRefreshed) {
        return alreadyRefreshed
    }

    try {
        return await requestNewAccessToken()
    } catch (error) {
        if (!isAxiosError(error) || error.response?.status !== 401) {
            throw error
        }
        // 잠금을 못 쓰는 환경에서 다른 탭과 같은 쿠키로 동시에 보냈을 수 있음:
        // 그 탭의 새 토큰이 저장되기를 잠깐 기다렸다가 확인하고, 없으면 바뀌었을 쿠키로 한 번만 다시 시도
        await sleep(RECHECK_DELAY_MS)
        const refreshedMeanwhile = tokenRefreshedSince(staleToken)
        if (refreshedMeanwhile) {
            return refreshedMeanwhile
        }
        return await requestNewAccessToken()
    }
}

// Web Locks: 같은 출처의 탭·창 중 한 번에 하나만 실행 (탭을 닫으면 잠금이 풀림)
// HTTPS·localhost 가 아니거나 지원하지 않는 브라우저면 잠금 없이 실행
async function withRefreshLock(task: () => Promise<string>): Promise<string> {
    if (typeof navigator !== 'undefined' && navigator.locks?.request) {
        return await navigator.locks.request(REFRESH_LOCK, task)
    }
    return await task()
}

/**
 * 리프레시 토큰 쿠키로 새 액세스 토큰을 받음 (탭·창 전체에서 한 번에 한 번만 재발급)
 * @param staleToken 401 을 받은 요청에 붙였던 액세스 토큰. 그 사이 다른 탭이 갱신했으면 재발급하지 않고 그 토큰을 씀
 */
export function refreshAccessTokenOnce(staleToken: string | null): Promise<string> {
    return withRefreshLock(() => refreshOrReuse(staleToken))
}
