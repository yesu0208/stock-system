package arile.toy.stocksystem.bffserver.discussion.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record PostEditRequest(
        @NotBlank @Size(max = 100) String title,
        @NotBlank @Size(max = 2000) String content
) {
}
