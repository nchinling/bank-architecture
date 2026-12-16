package sg.edu.rp.sandbox.ai.safr;

/**
 * A single {@code {pillar, reasonCode}} entry within a {@link SafrDecision}. This
 * is the agent's own copy of SAFR's {@code decision/ReasonEntry} contract.
 *
 * <p>Both fields are plain strings so the agent stays lenient to reason codes or
 * pillars it does not recognise: an unknown value is preserved and surfaced to the
 * user rather than causing a parse failure.
 *
 * @param pillar     the failing pillar (e.g. {@code KYA}, {@code BOUNDARY},
 *                   {@code CONTROL_LIBRARY}, {@code MANDATE}); may be unknown
 * @param reasonCode the reason code produced by that pillar; may be unknown
 */
public record ReasonEntry(
        String pillar,
        String reasonCode) {
}
