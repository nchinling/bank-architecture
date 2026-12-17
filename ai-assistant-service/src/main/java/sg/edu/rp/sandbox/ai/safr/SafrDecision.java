package sg.edu.rp.sandbox.ai.safr;

import java.util.ArrayList;
import java.util.List;

/**
 * The agent's own copy of SAFR's {@code decision/SafrDecision} contract. SAFR's
 * {@code POST /api/v1/validate} returns HTTP 200 with this JSON body for both
 * approved and rejected outcomes; a malformed request yields a 400 {@code ApiError}
 * instead.
 *
 * <p><strong>Fail-closed modelling.</strong> The {@code outcome} is kept as a plain
 * {@code String} rather than an enum deliberately: any value that is not exactly
 * {@code "APPROVED"} - including {@code null}, an unknown token, or garbage from a
 * non-SAFR responder - is treated as <em>not approved</em> (see {@link #isApproved()}).
 * This is the agent side of the fail-closed semantics in Requirements 11.5 and 11.10:
 * only a parseable, explicitly-approved decision may let a guarded action reach the
 * banking gateway.
 *
 * @param outcome the decision outcome, expected {@code "APPROVED"} or {@code "REJECTED"};
 *                any non-{@code "APPROVED"} value (incl. {@code null}/unknown) is not approved
 * @param reasons the failing {@code {pillar, reasonCode}} entries (empty when approved)
 */
public record SafrDecision(
        String outcome,
        List<ReasonEntry> reasons) {

    /**
     * {@code true} only when the outcome is exactly {@code "APPROVED"}. Any other
     * value - {@code null}, {@code "REJECTED"}, or an unexpected/garbage token - is
     * treated as not approved, so the caller fails closed (Requirements 11.5, 11.10).
     *
     * @return whether this decision is an explicit approval
     */
    public boolean isApproved() {
        return "APPROVED".equals(outcome);
    }

    /**
     * The reason-code strings of this decision, in order, for user-facing messaging
     * (used by task 18.3). Unknown or malformed entries are skipped defensively;
     * {@code null} reasons yields an empty list.
     *
     * @return the non-null reason-code strings carried by this decision
     */
    public List<String> reasonCodes() {
        List<String> codes = new ArrayList<>();
        if (reasons != null) {
            for (ReasonEntry entry : reasons) {
                if (entry != null && entry.reasonCode() != null) {
                    codes.add(entry.reasonCode());
                }
            }
        }
        return codes;
    }
}
