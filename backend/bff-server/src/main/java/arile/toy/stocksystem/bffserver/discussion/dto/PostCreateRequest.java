package arile.toy.stocksystem.bffserver.discussion.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record PostCreateRequest(
        // 길이 상한(컬럼 크기 이내 — 넘으면 DB 오류로 500 이 남)·형식 검사
        @NotBlank @Pattern(regexp = "^\\d{6}$", message = "종목 코드는 6자리 숫자여야 합니다") String stockCode,
        // 종목명은 서버가 종목 코드로 다시 찾아 씀(DiscussionService) — 못 찾을 때만 이 값을 씀
        @NotBlank @Size(max = 40) String stockName,
        @NotBlank @Size(max = 100) String title,
        @NotBlank @Size(max = 2000) String content
) {
}
