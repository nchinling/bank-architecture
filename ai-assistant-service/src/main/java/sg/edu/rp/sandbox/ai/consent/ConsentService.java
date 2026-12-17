package sg.edu.rp.sandbox.ai.consent;

import org.springframework.stereotype.Component;
import sg.edu.rp.sandbox.ai.bootstrap.AgentBootstrap;
import sg.edu.rp.sandbox.ai.config.AiProperties;
import sg.edu.rp.sandbox.ai.safr.AgentIdentity;
import sg.edu.rp.sandbox.ai.safr.MandateView;
import sg.edu.rp.sandbox.ai.safr.SafrAdminException;

import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;

/**
 * The trusted consent broker's service layer: it signs / looks up / revokes a user's
 * SAFR mandate for this service's agent, deriving the user identity strictly from the
 * caller (the verified JWT {@code sub}, passed in by the controller) and never from a
 * request body (Requirement 3.2).
 *
 * <p>Every operation first ensures the agent is bootstrapped
 * ({@link AgentBootstrap#ensureBootstrapped()}, which retries a SAFR that was
 * unreachable at startup, Requirement 1.6). If bootstrap still has not produced a
 * credential, each method throws {@link SafrAdminException} so callers fail closed:
 * the chat gate returns a "temporarily unavailable" turn and the consent endpoints map
 * to HTTP 503. A SAFR transport/admin failure surfaces the same way (the admin client
 * throws {@link SafrAdminException}).
 *
 * <p>Implements the narrow {@link ConsentChecker} seam the orchestrator depends on.
 */
@Component
public class ConsentService implements ConsentChecker {

    private final sg.edu.rp.sandbox.ai.safr.SafrAdminClient safrAdminClient;
    private final AgentIdentity agentIdentity;
    private final AgentBootstrap agentBootstrap;
    private final AiProperties properties;

    public ConsentService(sg.edu.rp.sandbox.ai.safr.SafrAdminClient safrAdminClient,
                          AgentIdentity agentIdentity,
                          AgentBootstrap agentBootstrap,
                          AiProperties properties) {
        this.safrAdminClient = safrAdminClient;
        this.agentIdentity = agentIdentity;
        this.agentBootstrap = agentBootstrap;
        this.properties = properties;
    }

    /**
     * Whether the user has an active mandate for the agent (Requirement 2.1). Ensures
     * bootstrap, fails closed by throwing when the agent has no credential, then asks
     * SAFR {@code GET /admin/mandates?userId=&agentId=}.
     */
    @Override
    public boolean isConsented(String userId) {
        String agentId = ensureBootstrappedAgentId();
        return safrAdminClient.hasActiveMandate(userId, agentId);
    }

    /**
     * Sign a consent mandate for the user and this agent (Requirement 3.1): scope = all
     * six guarded actions, subjects = empty (any destination), expiry = now + the
     * configured period ({@code ai.safr.mandate-expiry}, default {@code P3M}). Idempotent:
     * SAFR supersedes an existing active mandate on re-sign (Requirement 3.3).
     */
    public void grant(String userId) {
        String agentId = ensureBootstrappedAgentId();
        safrAdminClient.signMandate(userId, agentId, AgentBootstrap.ALL_ACTIONS,
                List.of(), expiresAt());
    }

    /**
     * Revoke the user's active mandate for the agent (Requirement 4). Idempotent: a
     * revoke when none exists is a no-op (the admin client no-ops when there is no
     * active mandate).
     */
    public void revoke(String userId) {
        String agentId = ensureBootstrappedAgentId();
        safrAdminClient.revokeByUser(userId, agentId);
    }

    /**
     * Consent status for the user: {@code consented} plus a best-effort {@code expiresAt}
     * (parsed from the active mandate when SAFR supplies one; {@code null} otherwise).
     * A single lookup is used so the endpoint returns both without a second round trip.
     */
    public ConsentView status(String userId) {
        String agentId = ensureBootstrappedAgentId();
        Optional<MandateView> active = safrAdminClient.findActiveMandate(userId, agentId);
        if (active.isEmpty()) {
            return new ConsentView(false, null);
        }
        return new ConsentView(true, parseInstant(active.get().expiresAt()));
    }

    /**
     * Ensure the agent is bootstrapped and return its resolved id. Throws
     * {@link SafrAdminException} (fail closed) when bootstrap could not produce a
     * credential (e.g. SAFR was unreachable), so no consent operation runs against an
     * unbootstrapped agent.
     */
    private String ensureBootstrappedAgentId() {
        agentBootstrap.ensureBootstrapped();
        if (!agentIdentity.isBootstrapped()) {
            throw new SafrAdminException("agent not bootstrapped");
        }
        return agentIdentity.getAgentId();
    }

    /**
     * {@code now + ai.safr.mandate-expiry}. A {@link Period} cannot be added to an
     * {@link Instant} directly (calendar units need a time zone), so the instant is taken
     * to UTC, the period added there, and the result converted back.
     */
    private Instant expiresAt() {
        Period period = parsePeriod(properties.getSafr().getMandateExpiry());
        return Instant.now().atZone(ZoneOffset.UTC).plus(period).toInstant();
    }

    private static Period parsePeriod(String iso) {
        try {
            return Period.parse(iso);
        } catch (DateTimeParseException | NullPointerException ex) {
            throw new SafrAdminException("invalid ai.safr.mandate-expiry: " + iso);
        }
    }

    private static Instant parseInstant(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(iso);
        } catch (DateTimeParseException ex) {
            // Best-effort expiry only: an unparseable value is reported as absent.
            return null;
        }
    }

    /**
     * The result of {@link #status(String)}: whether the user has consented and, when
     * known, when that consent expires ({@code null} if SAFR did not supply an expiry).
     */
    public record ConsentView(boolean consented, Instant expiresAt) {
    }
}
