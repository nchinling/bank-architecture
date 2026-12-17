package sg.edu.rp.sandbox.ai.safr;

import org.springframework.stereotype.Component;

/**
 * In-memory, thread-safe holder of the agent's resolved id and issued SAFR credential
 * for the lifetime of the process. SAFR returns a credential only once (at
 * registration), so {@code AgentBootstrap} stores it here and every guarded proxy call
 * reads it from here rather than from config.
 *
 * <p>Nothing is persisted: after a restart the holder is empty until bootstrap runs
 * again. The constructor performs no SAFR calls, so the bean constructs cleanly in a
 * {@code @SpringBootTest} context with no network. The credential is never logged.
 */
@Component
public class AgentIdentity {

    private volatile String agentId;
    private volatile String credential;

    /** Store the resolved agent id and its issued credential. */
    public void set(String agentId, String credential) {
        this.agentId = agentId;
        this.credential = credential;
    }

    /** The resolved agent id, or {@code null} before bootstrap. */
    public String getAgentId() {
        return agentId;
    }

    /** The issued credential, or {@code null} before bootstrap. Never logged. */
    public String getCredential() {
        return credential;
    }

    /** {@code true} once both the agent id and credential are set (non-blank). */
    public boolean isBootstrapped() {
        return agentId != null && !agentId.isBlank()
                && credential != null && !credential.isBlank();
    }
}
