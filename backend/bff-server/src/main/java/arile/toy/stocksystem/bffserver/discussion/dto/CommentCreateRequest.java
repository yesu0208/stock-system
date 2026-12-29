package arile.toy.stocksystem.bffserver.discussion.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CommentCreateRequest(
        @NotBlank @Size(max = 1000) String content   // 컬럼 크기 1000
) {
}
