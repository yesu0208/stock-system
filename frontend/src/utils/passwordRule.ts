// 비밀번호 규칙 (서버 UserSignUpRequest·ChangePasswordRequest·UserLoginRequest 와 같음)
//  - 8~20자
//  - 영어 소문자·숫자·특수문자(!@#$%^&*)만 사용
//  - 소문자·숫자·특수문자를 각각 1개 이상
export const PASSWORD_MIN_LENGTH = 8
export const PASSWORD_MAX_LENGTH = 20

const PASSWORD_DISALLOWED_CHARS = /[^a-z0-9!@#$%^&*]/g

/** 쓸 수 없는 문자(영어 대문자·한글·공백·그 밖의 기호)를 지운 값 */
export function sanitizePassword(value: string): string {
    return value.replace(PASSWORD_DISALLOWED_CHARS, '')
}

export function isPasswordLengthOk(value: string): boolean {
    return value.length >= PASSWORD_MIN_LENGTH && value.length <= PASSWORD_MAX_LENGTH
}
