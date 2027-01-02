package arile.toy.stocksystem.bffserver.security.stepup.dto;

import arile.toy.stocksystem.bffserver.security.stepup.StepUpMethod;

/** 화면이 본인 확인 창에 어떤 입력 칸(OTP 번호·비밀번호)을 띄울지 정함 */
public record StepUpMethodResponse(StepUpMethod method) {
}
