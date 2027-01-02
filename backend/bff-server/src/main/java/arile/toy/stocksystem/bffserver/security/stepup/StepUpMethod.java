package arile.toy.stocksystem.bffserver.security.stepup;

/** 추가 인증 방법: 2단계 인증을 켠 사용자는 OTP 번호, 아니면 비밀번호 */
public enum StepUpMethod {
    OTP,
    PASSWORD
}
