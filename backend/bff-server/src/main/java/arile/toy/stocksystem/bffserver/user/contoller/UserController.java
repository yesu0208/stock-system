package arile.toy.stocksystem.bffserver.user.contoller;

import arile.toy.stocksystem.bffserver.admin.service.AdminAccessService;
import arile.toy.stocksystem.bffserver.rank.client.RankApiClient;
import arile.toy.stocksystem.bffserver.rank.dto.RankHistoryResponse;
import arile.toy.stocksystem.bffserver.security.cookie.RefreshTokenCookieWriter;
import arile.toy.stocksystem.bffserver.security.repository.RefreshTokenRepository;
import arile.toy.stocksystem.bffserver.security.service.JwtService;
import arile.toy.stocksystem.bffserver.user.dto.*;
import arile.toy.stocksystem.bffserver.user.service.UserService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("api/v1/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;
    private final JwtService jwtService;
    private final AdminAccessService adminAccessService;
    private final RefreshTokenRepository refreshTokenRepository;
    private final RankApiClient rankApiClient;
    private final RefreshTokenCookieWriter refreshTokenCookieWriter;

    @PostMapping
    public ResponseEntity<UserDto> signUp(
            @Valid @RequestBody UserSignUpRequest userSignUpRequest
    ) {
        var userDto = userService.signUp(userSignUpRequest);
        return ResponseEntity.ok(userDto);
    }

    @PostMapping("/authenticate")
    public ResponseEntity<UserAuthenticationResponse> authenticate(
            @Valid @RequestBody UserLoginRequest userLoginRequest,
            HttpServletResponse response) {
        var userAuthenticationResponse = userService.authenticate(userLoginRequest, response);
        return ResponseEntity.ok(userAuthenticationResponse);
    }

    @PostMapping("/authenticate/otp")
    public ResponseEntity<UserAuthenticationResponse> authenticateWithOtp(
            @Valid @RequestBody OtpLoginRequest otpLoginRequest,
            HttpServletResponse response) {
        return ResponseEntity.ok(userService.authenticateWithOtp(otpLoginRequest, response));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
            @CookieValue(name = "refreshToken", required = false) String refreshToken,
            HttpServletResponse response) {

        if (refreshToken != null) {
            try {
                String jti = jwtService.getJtiFromRefreshToken(refreshToken);
                refreshTokenRepository.delete(jti);
            } catch (Exception ignored) {
            }
        }

        // 같은 속성(Path=/api/v1·Secure·SameSite)으로 지워야 브라우저가 삭제함 + 이전 Path=/ 쿠키도 삭제
        refreshTokenCookieWriter.clear(response);

        return ResponseEntity.ok().build();
    }

    @GetMapping("/check-username")
    public ResponseEntity<Map<String, Boolean>> checkUsername(@RequestParam String username) {
        boolean exists = userService.isUsernameExists(username);
        return ResponseEntity.ok(Map.of("exists", exists));
    }

    @GetMapping("/check-nickname")
    public ResponseEntity<Map<String, Boolean>> checkNickname(@RequestParam String nickname) {
        boolean exists = userService.isNicknameExists(nickname);
        return ResponseEntity.ok(Map.of("exists", exists));
    }

    @GetMapping("/all")
    public ResponseEntity<List<UserDto>> getAllUsers() {
        List<UserDto> userDtoList = userService.getAllUsers();
        return ResponseEntity.ok(userDtoList);
    }

    @GetMapping("/user")
    public ResponseEntity<UserDto> getUser(
            @AuthenticationPrincipal UserDetails user) {

        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        String username = user.getUsername();

        UserDto userDto = userService.getUserByUsername(username);
        var rank = rankApiClient.getRank(username);

        return ResponseEntity.ok(userDto.withRank(rank));
    }

    @GetMapping("/rank/history")
    public ResponseEntity<RankHistoryResponse> getRankHistory(
            @AuthenticationPrincipal UserDetails user,
            @RequestParam(required = false) String username,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        String targetUsername = adminAccessService.resolveTargetUsername(user, username);

        // 1부터 시작하는 페이지를 0부터로 (1 이하는 0). 빼기 전에 범위를 확인해 int 최솟값에서 넘치지 않게 함
        int zeroBasedPage = page > 1 ? page - 1 : 0;

        RankHistoryResponse response = rankApiClient.getRankHistory(targetUsername, zeroBasedPage, size);

        if (response == null) {
            return ResponseEntity.internalServerError().build();
        }

        return ResponseEntity.ok(response);
    }

    @PatchMapping("/password")
    public ResponseEntity<UserDto> changePassword(
            @Valid @RequestBody ChangePasswordRequest changePasswordRequest,
            @AuthenticationPrincipal UserDetails user,
            HttpServletResponse response
    ) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        UserDto userDto = userService.changePassword(user.getUsername(), changePasswordRequest);
        // 다른 기기의 토큰은 모두 폐기됨 → 이 브라우저만 새 리프레시 토큰으로 로그인 유지
        userService.reissueRefreshToken(user.getUsername(), response);
        return ResponseEntity.ok(userDto);
    }

    @PatchMapping("/nickname")
    public ResponseEntity<UserDto> changeNickname(
            @Valid @RequestBody ChangeNicknameRequest changeNicknameRequest,
            @AuthenticationPrincipal UserDetails user
    ) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        UserDto userDto = userService.changeNickname(user.getUsername(), changeNicknameRequest);
        return ResponseEntity.ok(userDto);
    }

    @PostMapping("/profile-image")
    public ResponseEntity<UserDto> changeProfileImage(
            @RequestParam("image") MultipartFile image,
            @AuthenticationPrincipal UserDetails user
    ) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        UserDto userDto = userService.changeProfileImage(user.getUsername(), image);
        return ResponseEntity.ok(userDto);
    }
}
