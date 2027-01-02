/**
 * 추가 인증 토큰(X-Step-Up-Token): 위험한 작업에 서버가 428 을 주면 본인 확인으로 토큰을 받아 원래 요청을 다시 보냄
 *  - 어느 작업에 확인이 필요한지는 서버가 정함 (화면은 428 을 받았을 때만 확인 창을 띄움)
 *  - 받은 토큰은 유효 시간 동안 기억 → 그 사이 다른 위험한 작업은 창 없이 바로 (사용자·만료는 서버가 확인)
 *  - 창은 한 번에 하나: 여러 요청이 동시에 428 을 받아도 같은 확인 결과를 함께 씀
 *  - axios 를 가져오지 않음 (axios.ts 가 이 파일을 씀)
 */

export class StepUpCancelledError extends Error {
    constructor() {
        super('본인 확인을 취소했습니다.')
    }
}

export interface StepUpIssued {
    stepUpToken: string
    expiresInSeconds: number
}

type Prompter = () => Promise<StepUpIssued>

// 서버의 만료보다 조금 먼저 잊음 (보내는 동안 만료되지 않게)
const EXPIRY_MARGIN_MS = 10_000

let prompter: Prompter | null = null
let remembered: { token: string; expiresAt: number } | null = null
let pending: Promise<string> | null = null

/** 확인 창(StepUpModal)이 떠 있는 동안 등록 */
export function setStepUpPrompter(next: Prompter | null) {
    prompter = next
}

/** 로그아웃 때 지움 (다른 사용자가 같은 탭에서 로그인해도 서버가 거절하지만, 남겨 둘 이유가 없음) */
export function forgetStepUpToken() {
    remembered = null
}

/**
 * 다시 보낼 때 쓸 토큰
 *  - 기억한 토큰이 있고 방금 거절된 토큰이 아니면 그것을 씀
 *  - 아니면 확인 창을 띄움 (취소하면 StepUpCancelledError)
 */
export function stepUpTokenFor(rejectedToken: string | null): Promise<string> {
    if (remembered && remembered.token !== rejectedToken && Date.now() < remembered.expiresAt) {
        return Promise.resolve(remembered.token)
    }
    remembered = null
    if (!prompter) {
        return Promise.reject(new StepUpCancelledError())
    }
    if (!pending) {
        pending = prompter()
            .then(({ stepUpToken, expiresInSeconds }) => {
                remembered = { token: stepUpToken, expiresAt: Date.now() + expiresInSeconds * 1000 - EXPIRY_MARGIN_MS }
                return stepUpToken
            })
            .finally(() => {
                pending = null
            })
    }
    return pending
}
