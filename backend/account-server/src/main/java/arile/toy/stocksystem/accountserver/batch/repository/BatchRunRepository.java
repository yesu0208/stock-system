package arile.toy.stocksystem.accountserver.batch.repository;

import arile.toy.stocksystem.accountserver.batch.entity.BatchRunEntity;
import arile.toy.stocksystem.accountserver.batch.entity.BatchStep;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Optional;

public interface BatchRunRepository extends JpaRepository<BatchRunEntity, Long> {

    Optional<BatchRunEntity> findByRunDateAndStep(LocalDate runDate, BatchStep step);
}
