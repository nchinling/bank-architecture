package sg.edu.rp.sandbox.account.service;

import org.springframework.stereotype.Component;
import sg.edu.rp.sandbox.account.domain.AccountRepository;
import sg.edu.rp.sandbox.common.error.BusinessException;

/**
 * Generates account numbers in the existing {@code ACC-dddd} shape
 * (e.g. {@code ACC-1001}..{@code ACC-2002}), zero-padded to at least four
 * digits, matching the format seeded for SAVINGS and CURRENT accounts.
 *
 * <p>Each candidate is checked for uniqueness against account-service's own
 * {@code accounts} table and the first free number is returned, retrying on a
 * clash. Uniqueness across <em>both</em> services is further guaranteed because
 * the payment mirror insert is unique-constrained on {@code account_number}: a
 * residual clash surfaces as a mirror failure and aborts the open (Req 2.4,
 * 3.7).
 *
 * <p>Exposed so {@code OpenAccountService} (task 8.2) can obtain a number via
 * {@link #next()} before persisting and mirroring a new deposit account.
 */
@Component
public class AccountNumberGenerator {

    /** Prefix shared by every account number. */
    private static final String PREFIX = "ACC-";

    /** Minimum digit width; existing numbers use four digits. */
    private static final int MIN_DIGITS = 4;

    /**
     * Candidate numbering starts here, clear of the seeded range
     * ({@code ACC-1001}..{@code ACC-2002}), so generated numbers never collide
     * with the demo seed data.
     */
    private static final long START_SEQUENCE = 3001L;

    /** Guard so a pathologically saturated table cannot loop forever. */
    private static final int MAX_ATTEMPTS = 1_000_000;

    private final AccountRepository accountRepository;

    public AccountNumberGenerator(AccountRepository accountRepository) {
        this.accountRepository = accountRepository;
    }

    /**
     * Produces the next unique account number in {@code ACC-dddd} format,
     * probing upward from the starting sequence and skipping any value that
     * already exists in the {@code accounts} table.
     *
     * @return a unique account number, e.g. {@code ACC-3001}
     * @throws BusinessException if no free number is found within the attempt cap
     */
    public String next() {
        for (long sequence = START_SEQUENCE; sequence < START_SEQUENCE + MAX_ATTEMPTS; sequence++) {
            String candidate = format(sequence);
            if (!accountRepository.existsByAccountNumber(candidate)) {
                return candidate;
            }
        }
        throw new BusinessException("ACCOUNT_NUMBER_EXHAUSTED",
                "Could not allocate a unique account number");
    }

    private static String format(long sequence) {
        return PREFIX + String.format("%0" + MIN_DIGITS + "d", sequence);
    }
}
