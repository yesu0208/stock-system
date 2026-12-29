package arile.toy.stocksystem.bffserver.user.storage;

import arile.toy.stocksystem.bffserver.exception.ClientErrorException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Component
public class LocalProfileImageStorage implements ProfileImageStorage {

    private static final String UPLOAD_DIR = "uploads/profile/";

    /** 업로드 허용 확장자 (소문자 비교). 업로드 파일은 /uploads/** 로 공개 제공되므로 html·svg 등 실행 가능한 형식을 차단 */
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(".jpg", ".jpeg", ".png", ".gif", ".webp");

    /** 업로드 허용 Content-Type (클라이언트가 보내는 값이라 보조 검증 용도) */
    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of("image/jpeg", "image/png", "image/gif", "image/webp");

    @Override
    public String store(MultipartFile file, String username) {
        String extension = validateAndGetExtension(file);

        try {
            Path uploadPath = Paths.get(UPLOAD_DIR);
            Files.createDirectories(uploadPath);

            String filename = username + "_" + UUID.randomUUID() + extension;
            Path savePath = uploadPath.resolve(filename);
            file.transferTo(savePath);

            return "/uploads/profile/" + filename;

        } catch (IOException e) {
            log.error("프로필 이미지 저장 실패. username={}", username, e);
            throw new ClientErrorException(HttpStatus.INTERNAL_SERVER_ERROR, "파일 업로드에 실패했습니다.");
        }
    }

    /** 빈 파일·허용되지 않은 확장자·Content-Type을 거부하고, 저장에 쓸 소문자 확장자를 반환 */
    private String validateAndGetExtension(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ClientErrorException(HttpStatus.BAD_REQUEST, "업로드할 이미지가 없습니다.");
        }

        String extension = extractExtension(file.getOriginalFilename()).toLowerCase(Locale.ROOT);
        if (!ALLOWED_EXTENSIONS.contains(extension)) {
            throw new ClientErrorException(HttpStatus.BAD_REQUEST,
                    "jpg, jpeg, png, gif, webp 형식의 이미지만 업로드할 수 있습니다.");
        }

        String contentType = file.getContentType();
        if (contentType == null || !ALLOWED_CONTENT_TYPES.contains(contentType.toLowerCase(Locale.ROOT))) {
            throw new ClientErrorException(HttpStatus.BAD_REQUEST,
                    "jpg, jpeg, png, gif, webp 형식의 이미지만 업로드할 수 있습니다.");
        }

        // 확장자·Content-Type 은 클라이언트가 마음대로 정할 수 있으므로 파일 앞부분(매직 바이트)으로 실제 형식 확인
        // 확장자와 실제 형식이 다르면 거부 (예: 이름만 .png 인 HTML)
        if (!matchesSignature(file, extension)) {
            throw new ClientErrorException(HttpStatus.BAD_REQUEST,
                    "이미지 파일 내용이 확장자와 맞지 않습니다.");
        }

        return extension;
    }

    /** 형식별 파일 시작 바이트 */
    static boolean matchesSignature(MultipartFile file, String extension) {
        byte[] head = new byte[12];
        int read;
        try (var in = file.getInputStream()) {
            if (in == null) {
                return false;
            }
            read = in.readNBytes(head, 0, head.length);
        } catch (IOException e) {
            return false;
        }
        return switch (extension) {
            case ".jpg", ".jpeg" -> read >= 3 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8 && (head[2] & 0xFF) == 0xFF;
            case ".png" -> read >= 8 && (head[0] & 0xFF) == 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G'
                    && head[4] == 0x0D && head[5] == 0x0A && head[6] == 0x1A && head[7] == 0x0A;
            case ".gif" -> read >= 6 && head[0] == 'G' && head[1] == 'I' && head[2] == 'F' && head[3] == '8'
                    && (head[4] == '7' || head[4] == '9') && head[5] == 'a';
            case ".webp" -> read >= 12 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                    && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P';
            default -> false;
        };
    }

    private String extractExtension(String originalFilename) {
        if (originalFilename == null || !originalFilename.contains(".")) {
            return "";
        }
        return originalFilename.substring(originalFilename.lastIndexOf("."));
    }
}
