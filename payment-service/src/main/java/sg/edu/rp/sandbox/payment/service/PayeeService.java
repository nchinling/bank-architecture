package sg.edu.rp.sandbox.payment.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import sg.edu.rp.sandbox.common.error.BusinessException;
import sg.edu.rp.sandbox.payment.domain.WirePayee;
import sg.edu.rp.sandbox.payment.domain.WirePayeeRepository;

import java.util.List;

/**
 * Saved-payee queries. All access is scoped to the owning customer; a caller can
 * only ever see payees whose {@code customerRef} matches their authenticated token.
 */
@Service
public class PayeeService {

    private final WirePayeeRepository repository;

    public PayeeService(WirePayeeRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public List<WirePayee> listForCustomer(String customerRef) {
        return repository.findByCustomerRefOrderByLabelAsc(customerRef);
    }

    /** Saves a new payee owned by the given customer. */
    @Transactional
    public WirePayee create(String customerRef, String label, String destinationAccount, String currency) {
        String resolvedCurrency = (currency == null || currency.isBlank())
                ? "SGD" : currency.trim().toUpperCase();
        WirePayee payee = new WirePayee(
                customerRef, label.trim(), destinationAccount.trim(), resolvedCurrency);
        return repository.save(payee);
    }

    /**
     * Deletes one of the customer's payees by id. Treats "not yours" the same as
     * "not found" to avoid leaking the existence of other customers' payees.
     */
    @Transactional
    public void delete(String customerRef, Long id) {
        WirePayee payee = repository.findById(id)
                .filter(p -> p.getCustomerRef().equals(customerRef))
                .orElseThrow(() -> new BusinessException("PAYEE_NOT_FOUND",
                        "No payee " + id + " for the current customer"));
        repository.delete(payee);
    }
}
