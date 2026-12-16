package sg.edu.rp.sandbox.ai.safr;

import java.math.BigDecimal;

/**
 * Transfer details carried in a {@link ValidationRequest} when the guarded action
 * is {@code transfer}. This mirrors SAFR's {@code web/TransferDetails} contract
 * (amount, currency, destination account, optional reference/code).
 *
 * <p>This is the agent's own copy of the contract: SAFR and this service do not
 * share code, so the shape is duplicated here as a plain Jackson record. For the
 * five read actions this is {@code null} (Requirement 16.6).
 *
 * @param amount             the transfer amount
 * @param currency           the transfer currency
 * @param destinationAccount the destination account identifier
 * @param code               an optional transfer reference/code
 */
public record TransferDetails(
        BigDecimal amount,
        String currency,
        String destinationAccount,
        String code) {
}
