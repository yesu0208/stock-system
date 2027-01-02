import axios from './axios'
import { tokenStorage } from '../utils/token'
import { disconnectStomp } from './stompClient'
import { forgetStepUpToken } from './stepUpToken'
import { refreshAccessTokenOnce } from './tokenRefresh'

export interface SignUpRequest { username: string; nickname: string; password: string }
export interface UserDto { id: number; username: string }
export interface LoginRequest { username: string; password: string }
// 2단계 인증을 쓰는 사용자는 비밀번호가 맞으면 토큰 대신 otpRequired·otpTicket 을 받음 → loginWithOtp
export interface LoginResponse { accessToken?: string; otpRequired?: boolean; otpTicket?: string }

// 회원가입
export async function signUp(req: SignUpRequest): Promise<UserDto> {
    const res = await axios.post<UserDto>('/users', req)
    return res.data
}

// 로그인 (JWT)
export async function login(req: LoginRequest): Promise<LoginResponse> {
    const res = await axios.post<LoginResponse>('/users/authenticate', req)
    if (res.data.accessToken) {
        tokenStorage.set(res.data.accessToken) // Broadcast + localStorage
    }
    return res.data
}

// 로그인 2단계: 비밀번호 단계에서 받은 확인표 + OTP 번호(6자리) 또는 복구 코드
//  400 번호 틀림(다시 입력) / 410 확인표 만료(처음부터) / 429 잠김(처음부터)
export async function loginWithOtp(otpTicket: string, code: string): Promise<LoginResponse> {
    const res = await axios.post<LoginResponse>('/users/authenticate/otp', { otpTicket, code })
    if (res.data.accessToken) {
        tokenStorage.set(res.data.accessToken)
    }
    return res.data
}

// 리프레시 토큰 쿠키로 새 액세스 토큰 받기 (비밀번호 변경 직후 이 브라우저의 로그인 유지용)
export async function refreshAccessToken(): Promise<string> {
    return refreshAccessTokenOnce(tokenStorage.get())
}

// username 중복 체크
export const checkUsernameAPI = async (username: string): Promise<{ exists: boolean }> => {
    const response = await axios.get(`/users/check-username`, { params: { username } })
    return response.data
}

// nickname 중복 체크
export const checkNicknameAPI = async (nickname: string): Promise<{ exists: boolean }> => {
    const response = await axios.get(`/users/check-nickname`, { params: { nickname } })
    return response.data
}

// 로그아웃
export async function logout() {
    await axios.post('/users/logout')

    // 1) 토큰 제거
    tokenStorage.clear()
    forgetStepUpToken()

    // 2) STOMP 연결 종료
    disconnectStomp()
}