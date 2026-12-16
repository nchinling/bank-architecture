package sg.edu.rp.sandbox.ai.safr;

import java.util.List;

/**
 * The agent-side resolved result of a SAFR validation call, so callers (the
 * transfer confirmation path in task 18.1 and the read-dispatch path in task 18.2)
 * can branch without re-parsing the HTTP response.
 *
 * <p><strong>Fail-closed design</strong> (see the design document's "Fail-closed
 * semantics on the AI_Assistant_Service side"): there are exactly three states.
 *
 * <ul>
 *   <li>{@link Status#APPROVED} - SAFR returned a parseable, explicitly-approved
 *       {@link SafrDecision}. This is the <em>only</em> state in which a guarded
 *       action may reach the banking gateway (Requirements 11.2, 11.7).</li>
 *   <li>{@link Status#REJECTED} - SAFR returned a parseable decision that was not
 *       approved, carrying its reason codes for user-facing messaging
 *       (Requirements 11.3, 11.8).</li>
 *   <li>{@link Status#UNAVAILABLE} - the call could not be resolved to a clean
 *       approved/rejected decision: a timeout, a connection failure, an unparseable
 *       body, or any other non-approved/invalid response. All of these are treated
 *       as "could not validate" and fail closed (Requirements 11.4, 11.5, 11.9,
 *       11.10).</li>
 * </ul>
 *
 * <p>A single outcome type is used (rather than returning a {@link SafrDecision}
 * plus a separate "could not validate" flag) because it collapses every fail-closed
 * branch into one exhaustive {@code switch} for the callers and makes the
 * reason-code payload available only where it exists (on a rejection).
 */
public final class SafrValidationOutcome {

    /** The three resolved states of a validation call. */
    public enum Status {
        /** Parseable, explicitly-approved decision - the only state allowed to proceed. */
        APPROVED,
        /** Parseable decision that was not approved; {@link #reasonCodes()} carries why. */
        REJECTED,
        /** Timeout, unreachable, unparseable, or any non-approved/invalid response - fail closed. */
        UNAVAILABLE
    }

    private final Status status;
    private final List<String> reasonCodes;

    private SafrValidationOutcome(Status status, List<String> reasonCodes) {
        this.status = status;
        this.reasonCodes = reasonCodes == null ? List.of() : List.copyOf(reasonCodes);
    }

    /** @return an APPROVED outcome (no reason codes). */
    public static SafrValidationOutcome approved() {
        return new SafrValidationOutcome(Status.APPROVED, List.of());
    }

    /**
     * @param reasonCodes the reason codes from the rejected decision (may be empty)
     * @return a REJECTED outcome carrying the given reason codes
     */
    public static SafrValidationOutcome rejected(List<String> reasonCodes) {
        return new SafrValidationOutcome(Status.REJECTED, reasonCodes);
    }

    /** @return an UNAVAILABLE outcome (timeout/unreachable/unparseable/invalid; fails closed). */
    public static SafrValidationOutcome unavailable() {
        return new SafrValidationOutcome(Status.UNAVAILABLE, List.of());
    }

    public Status status() {
        return status;
    }

    /** @return the rejection reason codes (empty unless {@link Status#REJECTED}). */
    public List<String> reasonCodes() {
        return reasonCodes;
    }

    /** @return {@code true} only for {@link Status#APPROVED} - the sole proceed state. */
    public boolean isApproved() {
        return status == Status.APPROVED;
    }

    public boolean isRejected() {
        return status == Status.REJECTED;
    }

    public boolean isUnavailable() {
        return status == Status.UNAVAILABLE;
    }

    @Override
    public String toString() {
        return "SafrValidationOutcome{status=" + status + ", reasonCodes=" + reasonCodes + '}';
    }
}
