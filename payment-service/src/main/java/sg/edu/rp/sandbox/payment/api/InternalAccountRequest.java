package sg.edu.rp.sandbox.payment.api;

import jakarta.validation.constraints.NotBlank;

import java.math.BigDecimal;

/**
 * Request body for the service-to-service mirror-account create endpoint. This
 * is sent by account-service during the open-account dual-write (Option A) so a
 * mirror row with the same account number, owner, currency, and balance exists
 * here and internal transfers can operate on the new account (Req 2.2, 3.8).
 *
 * <p>Unlike the edge DTOs, this carries the owning {@code customerRef}
 * explicitly because it is a trusted internal call, not a token-bearing edge
 * request. {@code currency} and {@code balance} are optional and default to SGD
 * and 0.00 respectively in the service.
 */
public record InternalAccountRequest(
        @NotBlank(message = "accountNumber is required") String accountNumber,
        @NotBlank(message = "customerRef is required") String customerRef,
        String currency,
        BigDecimal balance) {
}
