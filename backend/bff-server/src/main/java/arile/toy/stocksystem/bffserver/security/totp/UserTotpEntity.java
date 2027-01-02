package arile.toy.stocksystem.bffserver.security.totp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * 사용자별 2단계 인증 설정
 *  - 등록을 시작하면 enabled = false 로 비밀값만 저장, OTP 앱의 번호로 확인되면 enabled = true
 *  - 비밀값은 TotpSecretCipher 로 암호화한 값만 저장
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "user_totp")
public class UserTotpEntity {

    @Id
    private String username;

    @Column(nullable = false)
    private String secretCipher;

    @Column(nullable = false)
    private boolean enabled;

    @Column(nullable = false)
    private Instant createdDateTime;

    @Column(nullable = false)
    private Instant updatedDateTime;

    public static UserTotpEntity pending(String username, String secretCipher, Instant now) {
        UserTotpEntity entity = new UserTotpEntity();
        entity.username = username;
        entity.secretCipher = secretCipher;
        entity.enabled = false;
        entity.createdDateTime = now;
        entity.updatedDateTime = now;
        return entity;
    }

    /** 켜기 전에 등록을 다시 시작하면 비밀값만 바꿈 (앞서 보여 준 QR 은 더 쓸 수 없음) */
    public void replaceSecret(String secretCipher, Instant now) {
        this.secretCipher = secretCipher;
        this.updatedDateTime = now;
    }

    public void enable(Instant now) {
        this.enabled = true;
        this.updatedDateTime = now;
    }
}
