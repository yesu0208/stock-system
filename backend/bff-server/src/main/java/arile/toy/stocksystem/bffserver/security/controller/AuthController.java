package arile.toy.stocksystem.bffserver.security.controller;

import arile.toy.stocksystem.bffserver.security.cookie.RefreshTokenCookieWriter;
import arile.toy.stocksystem.bffserver.security.repository.RefreshTokenRepository;
import arile.toy.stocksystem.bffserver.security.service.JwtService;
import arile.toy.stocksystem.bffserver.user.service.UserService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final JwtService jwtService;
    private final UserService userService;
    private final RefreshTokenRepository refreshTokenRepository;
    private final RefreshTokenCookieWriter refreshTokenCookieWriter;

    @PostMapping("/refresh")
    public ResponseEntity<?> refreshToken(
            @CookieValue(name = "refreshToken", required = false) String refreshToken,
            HttpServletResponse response) {

        if (refreshToken == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        try {
            String username = jwtService.getUsernameFromRefreshToken(refreshToken);
            String jti = jwtService.getJtiFromRefreshToken(refreshToken);

            // 꺼내면서 삭제(원자적) — 같은 토큰으로 동시에 두 번 재발급되지 않게, 주인도 확인
            String owner = refreshTokenRepository.consume(jti);
            if (owner == null || !owner.equals(username)) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            }

            var userDetails = userService.loadUserByUsername(username);

            String newAccessToken = jwtService.generateAccessToken(userDetails);
            String newRefreshToken = jwtService.generateRefreshToken(userDetails);

            String newJti = jwtService.getJtiFromRefreshToken(newRefreshToken);

            refreshTokenRepository.save(
                    newJti,
                    username,
                    jwtService.getRefreshValidity()
            );

            // Secure·SameSite·Path 를 한곳에서
            refreshTokenCookieWriter.write(response, newRefreshToken, jwtService.getRefreshValidity());

            return ResponseEntity.ok(Map.of("accessToken", newAccessToken));

        } catch (Exception e) {
            
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
    }
}
