package sg.edu.rp.sandbox.account.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import sg.edu.rp.sandbox.account.PaymentMirrorClient;
import sg.edu.rp.sandbox.account.api.AccountResponse;
import sg.edu.rp.sandbox.account.config.ProductProperties;
import sg.edu.rp.sandbox.account.domain.Account;
import sg.edu.rp.sandbox.account.domain.AccountRepository;
import sg.edu.rp.sandbox.common.error.BusinessException;

/**
 * Orchestrates opening a new deposit account: validation, Treasures eligibility
 * and the account-service &rarr; payment-service dual-write (design Option A).
 *
 * <p>The owning customer is always the authenticated caller; no customer identity
 * is ever taken from the request body (Req 6.1, 6.3). New accounts open with
 * {@code currency=SGD}, {@code balance=0.00}, {@code status=ACTIVE} (Req 2.1, 3.1).
 *
 * <h2>Decision precedence (Req 3.3)</h2>
 * Checks are evaluated in order and the first failure wins:
 * <ol>
 *   <li>{@code customer_ref} present &rarr; else {@code NO_CUSTOMER_REF} (also
 *       enforced in the controller; kept here for correctness).</li>
 *   <li>account type in {@code {SAVINGS, CURRENT, INVESTMENT, TREASURES}} &rarr;
 *       else {@code UNKNOWN_PRODUCT} (Req 2.6).</li>
 *   <li>no existing open account of that type &rarr; else {@code DUPLICATE_PRODUCT}
 *       (Req 2.5, 3.5).</li>
 *   <li>(Treasures only) qualifying balance &ge; threshold &rarr; else
 *       {@code NOT_ELIGIBLE} (Req 3.1, 3.4).</li>
 * </ol>
 *
 * <h2>Dual-write (Option A, Req 2.2, 2.3, 3.8)</h2>
 * Within the {@code @Transactional} method: generate a unique number &rarr;
 * {@code accountRepository.save(...)} &rarr; {@code paymentMirrorClient.createMirror(...)}
 * <em>before</em> the local commit. A mirror failure throws, rolling back the
 * still-open transaction so no orphan account-service row is committed. For the
 * rare "mirror succeeded, local commit failed" path, a transaction synchronization
 * issues the idempotent compensating {@code deleteMirror(...)} after a rolled-back
 * completion, so there is never a mirror without a committed account row.
 */
@Service
public class OpenAccountService {

    /** The valid deposit account-type set (Req 2.6). */
    private static final Set<String> VALID_ACCOUNT_TYPES =
            Set.of("SAVINGS", "CURRENT", "INVESTMENT", "TREASURES");

    private static final String TREASURES = "TREASURES";
    private static final String SGD = "SGD";
    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String STATUS_CLOSED = "CLOSED";
    private static final BigDecimal OPENING_BALANCE = new BigDecimal("0.00");

    private final AccountRepository accountRepository;
    private final AccountNumberGenerator accountNumberGenerator;
    private final PaymentMirrorClient paymentMirrorClient;
    private final ProductProperties productProperties;

    public OpenAccountService(AccountRepository accountRepository,
                              AccountNumberGenerator accountNumberGenerator,
                              PaymentMirrorClient paymentMirrorClient,
                              ProductProperties productProperties) {
        this.accountRepository = accountRepository;
        this.accountNumberGenerator = accountNumberGenerator;
        this.paymentMirrorClient = paymentMirrorClient;
        this.productProperties = productProperties;
    }

    /**
     * Opens a deposit account of {@code accountType} owned by {@code customerRef}
     * and returns the created account.
     *
     * @param accountType the requested product type (SAVINGS, CURRENT, INVESTMENT,
     *                     TREASURES); compared case-sensitively against the valid set
     * @param customerRef the authenticated caller's customer reference (owner)
     * @return the created account as an {@link AccountResponse}
     * @throws BusinessException with {@code NO_CUSTOMER_REF}, {@code UNKNOWN_PRODUCT},
     *                           {@code DUPLICATE_PRODUCT}, {@code NOT_ELIGIBLE} or
     *                           {@code MIRROR_UNAVAILABLE} per the decision precedence
     *                           and dual-write contract
     */
    @Transactional
    public AccountResponse open(String accountType, String customerRef) {
        // 1. Authorization: customer_ref must be present (Req 3.3 step 1).
        if (customerRef == null || customerRef.isBlank()) {
            throw new BusinessException("NO_CUSTOMER_REF",
                    "Authenticated token has no customer reference");
        }

        // 2. Known product (Req 2.6, 3.3 step 2).
        if (accountType == null || !VALID_ACCOUNT_TYPES.contains(accountType)) {
            throw new BusinessException("UNKNOWN_PRODUCT",
                    "Unknown deposit account type: " + accountType);
        }

        var existing = accountRepository.findByCustomerRef(customerRef);

        // 3. Duplicate product: at most one open account per deposit type (Req 2.5, 3.5, 3.3 step 3).
        boolean alreadyHeld = existing.stream()
                .anyMatch(a -> accountType.equals(a.getAccountType())
                        && !STATUS_CLOSED.equals(a.getStatus()));
        if (alreadyHeld) {
            throw new BusinessException("DUPLICATE_PRODUCT",
                    "Customer already holds an open " + accountType + " account");
        }

        // 4. Treasures eligibility: qualifying balance >= threshold (Req 3.1, 3.2, 3.4, 3.3 step 4).
        if (TREASURES.equals(accountType)) {
            BigDecimal qualifyingBalance = qualifyingBalance(existing);
            BigDecimal threshold = productProperties.getTreasures().getEligibilityThreshold();
            if (qualifyingBalance.compareTo(threshold) < 0) {
                throw new BusinessException("NOT_ELIGIBLE",
                        "Qualifying balance " + qualifyingBalance
                                + " is below the Treasures eligibility threshold " + threshold);
            }
        }

        // 5. Dual-write (Option A): persist locally, then mirror before commit (Req 2.2, 2.3, 3.8).
        String accountNumber = accountNumberGenerator.next();
        Account account = new Account(
                accountNumber, customerRef, accountType, SGD, OPENING_BALANCE, STATUS_ACTIVE);
        Account saved = accountRepository.save(account);

        // Mirror the row in payment-service. A failure throws (MIRROR_UNAVAILABLE),
        // rolling back the still-open local transaction so no orphan row is committed.
        paymentMirrorClient.createMirror(accountNumber, customerRef, SGD, OPENING_BALANCE);

        // Compensating delete for the rare "mirror ok, commit failed" path: if this
        // transaction rolls back after the mirror was created, remove the mirror row so
        // there is never a mirror without a committed account-service row (Req 2.3).
        registerCompensatingDelete(accountNumber);

        return AccountResponse.from(saved);
    }

    /**
     * Qualifying balance = arithmetic sum, as {@code DECIMAL(19,2)}, of the
     * customer's deposit accounts whose currency is SGD and whose status is not
     * CLOSED (Req 3.2).
     */
    private BigDecimal qualifyingBalance(java.util.List<Account> accounts) {
        BigDecimal sum = accounts.stream()
                .filter(a -> SGD.equals(a.getCurrency()))
                .filter(a -> !STATUS_CLOSED.equals(a.getStatus()))
                .map(Account::getBalance)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Registers an after-completion hook that issues the idempotent compensating
     * {@code deleteMirror} only when the enclosing transaction rolled back after the
     * mirror had already been created successfully.
     */
    private void registerCompensatingDelete(String accountNumber) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    // Commit failed (or rolled back) after a successful mirror create:
                    // remove the orphaned mirror row. Delete is idempotent (absent row = success).
                    try {
                        paymentMirrorClient.deleteMirror(accountNumber);
                    } catch (RuntimeException ignored) {
                        // Best-effort compensation; the mirror delete is idempotent and can be
                        // retried. Swallow so completion handling is not disrupted.
                    }
                }
            }
        });
    }
}
