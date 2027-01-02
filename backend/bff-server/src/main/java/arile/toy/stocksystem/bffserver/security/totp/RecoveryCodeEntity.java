package arile.toy.stocksystem.bffserver.security.totp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/** 2단계 인증 복구 코드 (원문은 저장하지 않고 SHA-256 해시만, 한 번 쓰면 usedAt 기록) */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "user_totp_recovery_codes")
public class RecoveryCodeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long recoveryCodeId;

    @Column(nullable = false)
    private String username;

    @Column(nullable = false, length = 64)
    private String codeHash;

    private Instant usedAt;

    @Column(nullable = false)
    private Instant createdDateTime;

    public static RecoveryCodeEntity of(String username, String codeHash, Instant now) {
        RecoveryCodeEntity entity = new RecoveryCodeEntity();
        entity.username = username;
        entity.codeHash = codeHash;
        entity.createdDateTime = now;
        return entity;
    }
}
