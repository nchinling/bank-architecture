package sg.edu.rp.sandbox.ai.bootstrap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import sg.edu.rp.sandbox.ai.config.AiProperties;
import sg.edu.rp.sandbox.ai.safr.AgentIdentity;
import sg.edu.rp.sandbox.ai.safr.AgentView;
import sg.edu.rp.sandbox.ai.safr.IssuedAgent;
import sg.edu.rp.sandbox.ai.safr.SafrAdminClient;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * Registers this service's agent with SAFR once (Requirement 1) and installs its
 * boundary policy, storing the issued credential in {@link AgentIdentity} for the
 * process lifetime.
 *
 * <p><strong>Startup vs. lazy retry.</strong> {@link #onReady()} attempts bootstrap
 * eagerly on {@code ApplicationReadyEvent} but never fails startup: if SAFR is
 * unreachable it is swallowed and {@link #ensureBootstrapped()} retries lazily on the
 * next guarded use (Requirement 1.6). Until bootstrap succeeds, {@link AgentIdentity}
 * holds no credential and guarded proxy calls fail closed.
 *
 * <p>The issued credential is never logged.
 */
@Component
public class AgentBootstrap {

    private static final Logger log = LoggerFactory.getLogger(AgentBootstrap.class);

    /** The full set of guarded actions the agent is authorized for (Requirement 1.4). */
    public static final List<String> ALL_ACTIONS = List.of(
            "getCustomerProfile",
            "getAccounts",
            "getAccount",
            "getTransactions",
            "categorizeSpending",
            "transfer");

    private static final SecureRandom RANDOM = new SecureRandom();

    private final SafrAdminClient admin;
    private final AgentIdentity identity;
    private final AiProperties properties;

    public AgentBootstrap(SafrAdminClient admin, AgentIdentity identity, AiProperties properties) {
        this.admin = admin;
        this.identity = identity;
        this.properties = properties;
    }

    /**
     * Ensure the agent is registered, credentialed, and boundary-configured. Returns
     * immediately when already bootstrapped. On a SAFR failure the method logs and
     * returns <em>without</em> marking bootstrap complete, so the next call retries
     * (fail-closed until then). Synchronized so concurrent first calls do not
     * double-register.
     */
    public synchronized void ensureBootstrapped() {
        if (identity.isBootstrapped()) {
            return;
        }
        AiProperties.Safr safr = properties.getSafr();
        String configuredId = safr.getAgentId();
        String configuredCred = safr.getAgentCredential();
        String agentName = safr.getAgentName();

        try {
            Optional<AgentView> existing = admin.findAgent(configuredId);
            if (existing.isPresent()) {
                if (configuredCred != null && !configuredCred.isBlank()) {
                    // Already registered and we were handed the credential via config.
                    identity.set(configuredId, configuredCred);
                } else {
                    // Already registered but we hold no credential (e.g. after a restart).
                    // SAFR issues a credential only once, so re-register under a fresh id.
                    String freshId = configuredId + "-" + randomHex();
                    IssuedAgent issued = admin.registerAgent(freshId, agentName);
                    identity.set(freshId, issued.credentialValue());
                    log.warn("Configured agent id '{}' already exists but no credential was held; "
                            + "registered a fresh agent id '{}' because SAFR returns a credential only once",
                            configuredId, freshId);
                }
            } else {
                // Not registered: register under the configured id and keep the credential.
                IssuedAgent issued = admin.registerAgent(configuredId, agentName);
                identity.set(configuredId, issued.credentialValue());
            }

            admin.putBoundary(identity.getAgentId(), ALL_ACTIONS,
                    safr.getPerTransactionLimit(), safr.getDailyLimit());
        } catch (RuntimeException ex) {
            // SAFR unreachable or admin error: do not mark bootstrapped so a later call
            // retries. Never log the credential; log only the failure class.
            log.warn("SAFR bootstrap deferred: {}", ex.getClass().getSimpleName());
        }
    }

    /**
     * Eager bootstrap attempt once the context is ready. Swallows everything so an
     * unreachable SAFR never prevents the service from starting; the lazy retry in
     * {@link #ensureBootstrapped()} remains available.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        try {
            ensureBootstrapped();
        } catch (RuntimeException ignored) {
            // Already defensive inside ensureBootstrapped(); swallow anything else too.
        }
    }

    /** Eight random lowercase hex characters (4 bytes) for a fresh agent id suffix. */
    private static String randomHex() {
        byte[] bytes = new byte[4];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
