/**
 * 요청 ID: 같은 변경 요청을 다시 보내도(네트워크 재시도·응답 유실 후 재클릭·토큰 재발급 뒤 재전송) 서버가 한 번만 처리하게 한다.
 *  - Idempotency-Key 헤더와 주문 요청 ID(clientOrderId, FIX ClOrdID 와 같은 역할)에 쓴다.
 *  - crypto.randomUUID 는 HTTPS(보안 컨텍스트)·localhost 에서만 있으므로, 없으면 getRandomValues 로 만든다.
 */
export function newRequestId(): string {
    const c: Crypto | undefined = typeof crypto !== 'undefined' ? crypto : undefined
    if (c && typeof c.randomUUID === 'function') {
        return c.randomUUID()
    }
    const bytes = new Uint8Array(16)
    if (c && typeof c.getRandomValues === 'function') {
        c.getRandomValues(bytes)
    } else {
        for (let i = 0; i < bytes.length; i++) bytes[i] = Math.floor(Math.random() * 256)
    }
    return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('')
}
