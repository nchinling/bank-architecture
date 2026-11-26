package sg.edu.rp.sandbox.payment.api;

import sg.edu.rp.sandbox.payment.domain.WirePayee;

import java.time.Instant;

/**
 * Public view of a saved payee.
 */
public record PayeeResponse(
        Long id,
        String label,
        String destinationAccount,
        String currency,
        Instant createdAt) {

    public static PayeeResponse from(WirePayee p) {
        return new PayeeResponse(
                p.getId(), p.getLabel(), p.getDestinationAccount(), p.getCurrency(), p.getCreatedAt());
    }
}
