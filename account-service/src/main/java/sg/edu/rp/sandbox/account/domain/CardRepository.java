package sg.edu.rp.sandbox.account.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CardRepository extends JpaRepository<IssuedCard, Long> {

    List<IssuedCard> findByCustomerRef(String customerRef);

    Optional<IssuedCard> findByCardRef(String cardRef);

    boolean existsByCustomerRefAndProductCode(String customerRef, String productCode);
}
