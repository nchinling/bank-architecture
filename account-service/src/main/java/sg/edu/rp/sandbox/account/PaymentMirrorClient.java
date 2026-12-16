package sg.edu.rp.sandbox.account;

import java.math.BigDecimal;

/**
 * Service-to-service client for the payment-service mirror-account endpoints,
 * used by the open-account dual-write (design Option A).
 *
 * <p>Opening an {@code INVESTMENT}/{@code TREASURES} deposit account must cause a
 * mirrored row (same account number, owner, currency, balance) to exist in
 * payment-service so internal transfers can operate on the new account
 * (Req 2.2, 3.8). This interface is the seam the open-account service calls
 * inside its {@code @Transactional} method, just before the local commit.
 *
 * <p>The contract is strict (Req 2.3): {@link #createMirror} must throw on any
 * non-2xx response or transport failure so the enclosing, still-open transaction
 * rolls back and no orphan account-service row is committed. The concrete
 * implementation ({@link PaymentMirrorRestClient}) throws a
 * {@link sg.edu.rp.sandbox.common.error.BusinessException} with code
 * {@code MIRROR_UNAVAILABLE} (mapped to HTTP 502) in that case.
 *
 * <p>Kept as an interface so property tests (e.g. the dual-write atomicity
 * property) can stub a succeeding or throwing variant without a live
 * payment-service, mirroring how the AI properties stub their clients.
 */
public interface PaymentMirrorClient {

    /**
     * Idempotently create the payment-service mirror row for a newly opened
     * account by calling {@code POST /internal/accounts}.
     *
     * @param accountNumber the assigned account number (shared across both services)
     * @param customerRef   the owning customer reference (token-derived)
     * @param currency      the account currency (e.g. {@code SGD})
     * @param balance       the opening balance (e.g. {@code 0.00})
     * @throws sg.edu.rp.sandbox.common.error.BusinessException with code
     *         {@code MIRROR_UNAVAILABLE} if the mirror cannot be made to exist
     *         (non-2xx response or transport error), so the open rolls back.
     */
    void createMirror(String accountNumber, String customerRef, String currency, BigDecimal balance);

    /**
     * Idempotently remove the payment-service mirror row for an account by
     * calling {@code DELETE /internal/accounts/{accountNumber}}. Used only as the
     * compensating path for the rare "mirror succeeded, local commit failed"
     * case (Req 2.3); an absent row is treated as success.
     *
     * @param accountNumber the account number whose mirror row should be removed
     * @throws sg.edu.rp.sandbox.common.error.BusinessException with code
     *         {@code MIRROR_UNAVAILABLE} if the delete fails (non-2xx or transport error)
     */
    void deleteMirror(String accountNumber);
}
