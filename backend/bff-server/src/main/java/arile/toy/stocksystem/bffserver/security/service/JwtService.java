package arile.toy.stocksystem.bffserver.security.service;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

@Service
public class JwtService {

    private static final Logger logger = LoggerFactory.getLogger(JwtService.class);

    private static final long ACCESS_VALIDITY = 15 * 60 * 1000;
    private static final long REFRESH_VALIDITY = 7 * 24 * 60 * 60 * 1000;

    private final SecretKey key;

    public JwtService(@Value("${jwt.secret-key}") String key) {
        this.key = Keys.hmacShaKeyFor(Decoders.BASE64.decode(key));
    }

    public String generateAccessToken(UserDetails userDetails) {

        var now = new Date();
        var exp = new Date(now.getTime() + ACCESS_VALIDITY);

        return Jwts.builder()
                .subject(userDetails.getUsername())
                .claim("type", "access")
                // 권한을 토큰에 담아 요청마다 DB 에서 사용자를 다시 읽지 않게 함
                .claim("role", userDetails.getAuthorities().stream()
                        .map(GrantedAuthority::getAuthority)
                        .findFirst().orElse("ROLE_USER"))
                .issuedAt(now)
                .expiration(exp)
                .signWith(key)
                .compact();
    }

    public String generateRefreshToken(UserDetails userDetails) {

        String jti = UUID.randomUUID().toString();
        var now = new Date();
        var exp = new Date(now.getTime() + REFRESH_VALIDITY);

        return Jwts.builder()
                .subject(userDetails.getUsername())
                .claim("type", "refresh")
                .claim("jti", jti)
                .issuedAt(now)
                .expiration(exp)
                .signWith(key)
                .compact();
    }

    public String getUsernameFromAccessToken(String token) {
        try {
            Claims claims = parseClaims(token);

            if (!"access".equals(claims.get("type"))) {
                throw new JwtException("Invalid token type");
            }

            return claims.getSubject();

        } catch (ExpiredJwtException e) {
            return null;
        }
    }

    /**
     * 액세스 토큰의 사용자·권한·발급 시각 (만료면 null)
     * role 이 null 이면 role 클레임이 없는 예전 토큰 → 호출부가 DB 로 권한을 확인
     */
    public AccessTokenClaims parseAccessToken(String token) {
        try {
            Claims claims = parseClaims(token);
            if (!"access".equals(claims.get("type"))) {
                throw new JwtException("Invalid token type");
            }
            Date issuedAt = claims.getIssuedAt();
            return new AccessTokenClaims(claims.getSubject(), claims.get("role", String.class),
                    issuedAt == null ? null : issuedAt.toInstant());
        } catch (ExpiredJwtException e) {
            return null;
        }
    }

    public record AccessTokenClaims(String username, String role, Instant issuedAt) {
    }

    public String getUsernameFromRefreshToken(String token) {
        Claims claims = parseClaims(token);

        if (!"refresh".equals(claims.get("type"))) {
            throw new JwtException("Invalid token type");
        }

        return claims.getSubject();
    }

    public String getJtiFromRefreshToken(String token) {
        Claims claims = parseClaims(token);

        return claims.get("jti", String.class);
    }

    private Claims parseClaims(String token) {
        try {
            return Jwts.parser()
                    .verifyWith(key)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
        } catch (ExpiredJwtException e) {
            logger.warn("JWT expired at {}. Current time: {}. Allowed clock skew: {}ms",
                    e.getClaims().getExpiration(),
                    new Date(),
                    0);
            throw e;
        } catch (JwtException e) {
            logger.error("JWT parsing error", e);
            throw e;
        }
    }

    public long getRefreshValidity() {
        return REFRESH_VALIDITY;
    }
}
