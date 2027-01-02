import api from './axios'
import type { StepUpIssued } from './stepUpToken'

// 추가 인증 API (로그인 필요)
//  2단계 인증을 켠 사용자는 OTP 번호, 아니면 비밀번호로 확인
//  틀리면 400, 5번 틀려 잠기면 429 (문구는 서버가 정함)

export type StepUpMethod = 'OTP' | 'PASSWORD'

export async function getStepUpMethod(): Promise<StepUpMethod> {
    const res = await api.get<{ method: StepUpMethod }>('/auth/step-up')
    return res.data.method
}

export async function issueStepUp(req: { code?: string; password?: string }): Promise<StepUpIssued> {
    const res = await api.post<StepUpIssued>('/auth/step-up', req)
    return res.data
}
