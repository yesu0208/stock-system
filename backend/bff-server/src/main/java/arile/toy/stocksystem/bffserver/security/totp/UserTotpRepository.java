package arile.toy.stocksystem.bffserver.security.totp;

import org.springframework.data.jpa.repository.JpaRepository;

public interface UserTotpRepository extends JpaRepository<UserTotpEntity, String> {
}
