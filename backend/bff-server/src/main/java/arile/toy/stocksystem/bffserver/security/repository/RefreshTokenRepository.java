package arile.toy.stocksystem.bffserver.security.repository;

import java.time.Instant;
import java.util.Optional;

public interface RefreshTokenRepository {
    void save(String jti, String username, long ttlMillis);
    boolean exists(String jti);
    void delete(String jti);

    /**
     * 한 번만 쓸 수 있게 꺼내면서 삭제 (GETDEL, 원자적)
     * (exists → delete 두 단계로 하면 그 사이에 같은 토큰으로 동시에 재발급할 때 둘 다 통과함)
     * 꺼낸 토큰에는 재발급에 쓴 시각을 남겨, 같은 토큰이 다시 오면 알아챌 수 있게 한다 ({@link #rotatedAt})
     * @return 토큰 주인(username), 없거나 이미 쓴 토큰이면 null
     */
    String consume(String jti);

    /**
     * 이 토큰을 재발급에 쓴 시각
     * @return 재발급에 쓴 적이 없으면(처음부터 없던 토큰, 로그아웃·폐기로 지운 토큰) 빈 값
     */
    Optional<Instant> rotatedAt(String jti);

    /** 이 사용자의 리프레시 토큰을 모두 폐기 (비밀번호 변경·강제 로그아웃) */
    void deleteAllByUsername(String username);
}
