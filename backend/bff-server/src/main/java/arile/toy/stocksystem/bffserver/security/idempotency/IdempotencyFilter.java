package arile.toy.stocksystem.bffserver.security.idempotency;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Idempotency-Key: 같은 변경 요청이 다시 오면(응답 유실 뒤 재전송, 토큰 재발급·추가 인증 뒤 자동 재전송) 한 번만 처리
 *  - 대상: 로그인한 사용자의 /api/** POST·PUT·PATCH·DELETE 중 Idempotency-Key 헤더가 있는 요청 (없으면 그대로 처리)
 *  - Redis idem:{사용자}:{키}
 *      처음 → '처리 중' 표시(60초) 후 처리 → 결과(상태·본문)를 24시간 저장
 *      처리 중에 같은 요청 → 409 / 같은 키로 다른 요청 → 422 / 저장된 결과 → 처리하지 않고 그대로 재생(Idempotent-Replayed: true)
 *  - '같은 요청' = 메서드·경로·쿼리·본문의 SHA-256 (같은 키를 다른 API 에 쓰면 422)
 *  - 저장하지 않는 응답: 5xx, 408·425·428(추가 인증 필요)·429 — 다시 보내야 하는 응답이라, 저장하면 인증 뒤 재전송에도 같은 실패가 재생됨
 *  - 인증 API(/api/{버전}/auth/**, /api/{버전}/users/**)는 키가 있어도 그대로 처리: 응답에 토큰·복구 코드·OTP 비밀값이 있어
 *    Redis 에 24시간 남기면 안 되고, 다시 보내도 결과가 같거나(재발급·설정) 다시 확인하는 것이 맞음(로그인·비밀번호)
 *  - Redis 를 쓸 수 없으면 처리하지 않고 503 ('한 번만'을 보장할 수 없으면 중복보다 실패가 나음)
 *  - 보안 필터 다음에 둠 (사용자별로 나누고, 인증·권한 실패는 저장할 필요가 없으므로)
 */
@Slf4j
public class IdempotencyFilter extends OncePerRequestFilter {

    public static final String HEADER = "Idempotency-Key";
    public static final String REPLAYED_HEADER = "Idempotent-Replayed";

    static final String KEY_PREFIX = "idem:";
    static final Duration IN_PROGRESS_TTL = Duration.ofSeconds(60);
    static final Duration RESULT_TTL = Duration.ofHours(24);
    static final int MAX_BODY_BYTES = 64 * 1024;

    private static final String IN_PROGRESS = "P";
    private static final String DONE = "D";
    private static final Pattern VALID_KEY = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");
    private static final Set<Integer> RETRYABLE_4XX = Set.of(408, 425, 428, 429);
    private static final Pattern AUTH_PATH = Pattern.compile("/api/[^/]+/(auth|users)(/.*)?");

    private final StringRedisTemplate redisTemplate;

    public IdempotencyFilter(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !WRITE_METHODS.contains(request.getMethod().toUpperCase())
                || request.getHeader(HEADER) == null
                || !request.getRequestURI().startsWith("/api/")
                || AUTH_PATH.matcher(request.getRequestURI()).matches();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String username = currentUsername();
        if (username == null) {
            chain.doFilter(request, response);   // 로그인 전 요청은 키를 쓰지 않음 (인증은 보안 필터가 맡음)
            return;
        }
        String key = request.getHeader(HEADER);
        if (!VALID_KEY.matcher(key).matches()) {
            writeError(response, HttpStatus.BAD_REQUEST, "Idempotency-Key 는 영문·숫자·'-'·'_' 8~64자여야 합니다.");
            return;
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            writeError(response, HttpStatus.CONTENT_TOO_LARGE, "Idempotency-Key 를 쓸 수 있는 본문 크기(64KB)를 넘었습니다.");
            return;
        }

        String fingerprint = fingerprint(request, body);
        String redisKey = KEY_PREFIX + username + ":" + key;

        Boolean acquired;
        String existing;
        try {
            acquired = redisTemplate.opsForValue().setIfAbsent(redisKey, IN_PROGRESS + "|" + fingerprint, IN_PROGRESS_TTL);
            existing = Boolean.TRUE.equals(acquired) ? null : redisTemplate.opsForValue().get(redisKey);
        } catch (RuntimeException e) {
            log.error("Idempotency store unavailable. username={}", username, e);
            writeError(response, HttpStatus.SERVICE_UNAVAILABLE, "잠시 후 다시 시도해 주세요.");
            return;
        }

        if (!Boolean.TRUE.equals(acquired)) {
            answerExisting(response, existing, fingerprint);
            return;
        }

        ContentCachingResponseWrapper wrapped = new ContentCachingResponseWrapper(response);
        boolean stored = false;
        try {
            chain.doFilter(new CachedBodyRequest(request, body), wrapped);
            int status = wrapped.getStatus();
            if (isStorable(status)) {
                store(redisKey, fingerprint, status, wrapped.getContentType(), wrapped.getContentAsByteArray());
                stored = true;
            }
        } finally {
            if (!stored) {
                release(redisKey);
            }
            wrapped.copyBodyToResponse();
        }
    }

    /** 결과가 확정된 응답만 저장 (5xx 와 '다시 보내라'는 4xx 는 제외) */
    static boolean isStorable(int status) {
        return status < 500 && !RETRYABLE_4XX.contains(status);
    }

    private void answerExisting(HttpServletResponse response, String existing, String fingerprint) throws IOException {
        if (existing == null || existing.startsWith(IN_PROGRESS + "|")) {
            // 만료와 겹친 드문 경우(existing == null)도 처리 중으로 봄 → 다시 보내면 처리됨
            boolean same = existing == null || existing.substring(2).equals(fingerprint);
            writeError(response, same ? HttpStatus.CONFLICT : HttpStatus.UNPROCESSABLE_ENTITY,
                    same ? "같은 요청을 처리하는 중입니다. 잠시 후 다시 시도해 주세요." : "이 Idempotency-Key 는 다른 요청에 이미 쓰였습니다.");
            return;
        }
        // D|상태|base64(콘텐츠 타입)|지문|base64(본문)
        String[] parts = existing.split("\\|", -1);
        if (!parts[3].equals(fingerprint)) {
            writeError(response, HttpStatus.UNPROCESSABLE_ENTITY, "이 Idempotency-Key 는 다른 요청에 이미 쓰였습니다.");
            return;
        }
        response.setStatus(Integer.parseInt(parts[1]));
        String contentType = new String(Base64.getDecoder().decode(parts[2]), StandardCharsets.UTF_8);
        if (!contentType.isEmpty()) {
            response.setContentType(contentType);
        }
        response.setHeader(REPLAYED_HEADER, "true");
        byte[] body = Base64.getDecoder().decode(parts[4]);
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
    }

    private void store(String redisKey, String fingerprint, int status, String contentType, byte[] body) {
        String value = String.join("|", DONE, Integer.toString(status),
                Base64.getEncoder().encodeToString((contentType == null ? "" : contentType).getBytes(StandardCharsets.UTF_8)),
                fingerprint, Base64.getEncoder().encodeToString(body));
        try {
            redisTemplate.opsForValue().set(redisKey, value, RESULT_TTL);
        } catch (RuntimeException e) {
            // 처리는 끝났으므로 응답은 그대로 보냄 (처리 중 표시는 60초 뒤 만료)
            log.error("Idempotency result could not be stored. key={}", redisKey, e);
        }
    }

    private void release(String redisKey) {
        try {
            redisTemplate.delete(redisKey);
        } catch (RuntimeException e) {
            log.error("Idempotency in-progress mark could not be released. key={}", redisKey, e);
        }
    }

    static String fingerprint(HttpServletRequest request, byte[] body) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String query = request.getQueryString();
            digest.update((request.getMethod().toUpperCase() + "\n" + request.getRequestURI() + "\n"
                    + (query == null ? "" : query) + "\n").getBytes(StandardCharsets.UTF_8));
            digest.update(body);
            return HexFormat.of().formatHex(digest.digest());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String currentUsername() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication instanceof AnonymousAuthenticationToken
                || !authentication.isAuthenticated()) {
            return null;
        }
        return authentication.getName();
    }

    private static void writeError(HttpServletResponse response, HttpStatus status, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        // GlobalExceptionHandler 의 ErrorResponse 와 같은 모양 {status, message}
        response.getWriter().write("{\"status\":\"" + status.name() + "\",\"message\":\"" + message.replace("\"", "\\\"") + "\"}");
    }

    /** 이미 읽은 본문을 컨트롤러가 다시 읽을 수 있게 */
    static final class CachedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream input = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return input.read();
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    return input.read(b, off, len);
                }

                @Override
                public boolean isFinished() {
                    return input.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException();
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            String encoding = getCharacterEncoding() == null ? StandardCharsets.UTF_8.name() : getCharacterEncoding();
            return new BufferedReader(new InputStreamReader(getInputStream(), Charset.forName(encoding)));
        }
    }
}
