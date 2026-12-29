package arile.toy.stocksystem.bffserver.security.repository;

public interface RefreshTokenRepository {
    void save(String jti, String username, long ttlMillis);
    boolean exists(String jti);
    void delete(String jti);

    /**
     * 한 번만 쓸 수 있게 꺼내면서 삭제 (GETDEL, 원자적)
     * (exists → delete 두 단계로 하면 그 사이에 같은 토큰으로 동시에 재발급할 때 둘 다 통과함)
     * @return 토큰 주인(username), 없거나 이미 쓴 토큰이면 null
     */
    String consume(String jti);

    /** 이 사용자의 리프레시 토큰을 모두 폐기 (비밀번호 변경·강제 로그아웃) */
    void deleteAllByUsername(String username);
}
