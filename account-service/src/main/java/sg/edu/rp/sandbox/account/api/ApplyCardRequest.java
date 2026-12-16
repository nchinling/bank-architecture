package sg.edu.rp.sandbox.account.api;

/**
 * Request body for applying for a credit card.
 * Carries ONLY the product code; the owner is always derived from the token's
 * {@code customer_ref} claim, never from the request body (Req 6.3).
 */
public record ApplyCardRequest(String productCode) {
}
