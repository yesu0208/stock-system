// 계좌 초기화 — 장이 모두 끝난 뒤(20:00 이후)·미체결/예약 주문이 없을 때만 (서버가 확인하고 이유를 돌려줌)
import api from './axios'

export async function resetMyAccount(): Promise<void> {
    await api.post('/account/reset')
}
