package sg.edu.rp.sandbox.payment.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface WirePayeeRepository extends JpaRepository<WirePayee, Long> {

    List<WirePayee> findByCustomerRefOrderByLabelAsc(String customerRef);
}
