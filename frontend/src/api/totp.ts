import axios from './axios'

// 2단계 인증(OTP) 설정 API (로그인 필요)
//  번호가 틀리면 400, 5번 틀려 잠기면 429, 이미 켜져 있는데 등록을 시작하면 409

export interface TotpStatus { enabled: boolean; recoveryCodesLeft: number }
export interface TotpSetup { secret: string; otpauthUri: string }

export async function getTotpStatus(): Promise<TotpStatus> {
    const res = await axios.get<TotpStatus>('/auth/totp')
    return res.data
}

// 새 비밀값으로 등록 시작 (아직 꺼진 상태) → OTP 앱에 넣을 키와 otpauth 주소
export async function setupTotp(): Promise<TotpSetup> {
    const res = await axios.post<TotpSetup>('/auth/totp/setup', {})
    return res.data
}

// 앱의 번호가 맞으면 켜짐 → 복구 코드 10개 (이 응답에서 한 번만 받음)
export async function enableTotp(code: string): Promise<string[]> {
    const res = await axios.post<{ recoveryCodes: string[] }>('/auth/totp/enable', { code })
    return res.data.recoveryCodes
}

// OTP 번호 또는 복구 코드로 끔
export async function disableTotp(code: string): Promise<void> {
    await axios.post('/auth/totp/disable', { code })
}

// OTP 번호 또는 복구 코드로 복구 코드 새로 발급 (이전 코드는 모두 무효)
export async function regenerateRecoveryCodes(code: string): Promise<string[]> {
    const res = await axios.post<{ recoveryCodes: string[] }>('/auth/totp/recovery-codes', { code })
    return res.data.recoveryCodes
}
