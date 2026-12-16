package sg.edu.rp.sandbox.payment.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import sg.edu.rp.sandbox.common.error.BusinessException;
import sg.edu.rp.sandbox.payment.domain.Account;
import sg.edu.rp.sandbox.payment.domain.AccountRepository;

import java.math.BigDecimal;

/**
 * Service-to-service support for the account-service open-account dual-write
 * (Option A). account-service persists its own {@code accounts} row and then
 * asks payment-service to create a mirror row here so internal transfers can
 * operate on the new account (Req 2.2, 3.8). The compensating delete covers the
 * rare "mirror succeeded, account-service commit failed" path (Req 2.3).
 *
 * <p>Both operations are idempotent on {@code account_number} so a retried open
 * can never create a duplicate mirror, and a repeated delete is a no-op. These
 * methods are reached only via the internal controller and never through the
 * gateway or the transfer path.
 */
@Service
public class InternalAccountService {

    private static final BigDecimal MIRROR_BALANCE = new BigDecimal("0.00");
    private static final String ACTIVE_STATUS = "ACTIVE";
    private static final String DEFAULT_CURRENCY = "SGD";

    private final AccountRepository accounts;

    public InternalAccountService(AccountRepository accounts) {
        this.accounts = accounts;
    }

    /**
     * Reports whether a mirror row already exists for the given account number.
     * Lets the internal controller distinguish an idempotent repeat (200) from
     * a fresh create (201) without inspecting the repository directly.
     */
    @Transactional(readOnly = true)
    public boolean existsByAccountNumber(String accountNumber) {
        if (accountNumber == null || accountNumber.isBlank()) {
            return false;
        }
        return accounts.existsByAccountNumber(accountNumber);
    }

    /**
     * Idempotently creates a mirror account row. If a row with the same
     * {@code accountNumber} already exists it is treated as success (no duplicate
     * is inserted), so a retried open is safe.
     *
     * @param accountNumber the account number, must match the account-service row
     * @param customerRef   the owning customer reference
     * @param currency      the currency; defaults to SGD when blank
     * @param balance       the opening balance; defaults to 0.00 when null
     */
    @Transactional
    public Account createMirror(String accountNumber, String customerRef,
                                String currency, BigDecimal balance) {
        if (accountNumber == null || accountNumber.isBlank()) {
            throw new BusinessException("INVALID_ACCOUNT_NUMBER",
                    "Mirror account number must be provided");
        }
        if (customerRef == null || customerRef.isBlank()) {
            throw new BusinessException("INVALID_CUSTOMER_REF",
                    "Mirror customer reference must be provided");
        }

        // Idempotent: an existing matching row is treated as success.
        return accounts.findByAccountNumber(accountNumber)
                .orElseGet(() -> accounts.save(new Account(
                        accountNumber,
                        customerRef,
                        (currency == null || currency.isBlank()) ? DEFAULT_CURRENCY : currency,
                        balance == null ? MIRROR_BALANCE : balance,
                        ACTIVE_STATUS)));
    }

    /**
     * Idempotently removes a mirror account row by account number. Absence of a
     * row is treated as success, supporting the compensating rollback path.
     *
     * @param accountNumber the account number of the mirror row to remove
     */
    @Transactional
    public void deleteMirror(String accountNumber) {
        if (accountNumber == null || accountNumber.isBlank()) {
            return;
        }
        accounts.deleteByAccountNumber(accountNumber);
    }
}
