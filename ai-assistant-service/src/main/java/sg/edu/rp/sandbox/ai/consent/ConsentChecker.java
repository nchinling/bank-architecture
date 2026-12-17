package sg.edu.rp.sandbox.ai.consent;

/**
 * Narrow seam the chat orchestrator depends on to gate a turn on the user's consent
 * (Requirement 5). Only the read check is needed on the chat path; granting and
 * revoking are HTTP concerns handled by {@code ConsentController} against the concrete
 * {@link ConsentService}.
 *
 * <p>Extracting this one-method interface keeps {@link sg.edu.rp.sandbox.ai.orchestrator.DefaultChatOrchestrator}
 * decoupled from the SAFR-backed {@link ConsentService} (a {@code RestClient}-wired
 * {@code @Component}), so unit/property tests can supply a trivial in-memory stub that
 * never touches the network.
 */
public interface ConsentChecker {

    /**
     * Whether the user (JWT {@code sub}) has an active SAFR mandate for this agent.
     * Implementations ensure the agent is bootstrapped first and fail closed by
     * throwing (not returning {@code false}) when SAFR cannot be reached, so callers
     * can distinguish "known not consented" from "could not determine".
     *
     * @throws sg.edu.rp.sandbox.ai.safr.SafrAdminException if SAFR is unreachable or the
     *     agent is not bootstrapped
     */
    boolean isConsented(String userId);
}
