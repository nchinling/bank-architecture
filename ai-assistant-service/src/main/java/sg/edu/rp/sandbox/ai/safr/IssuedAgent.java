package sg.edu.rp.sandbox.ai.safr;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * The agent's own copy of SAFR's agent-registration response, deserialized from
 * {@code POST /admin/agents}. Unlike {@link AgentView}, this carries
 * {@link #credentialValue()} - the agent's secret credential, which SAFR returns
 * <strong>exactly once</strong> at registration time. It is held in memory (see
 * {@code AgentIdentity}) for the process lifetime and is never logged or returned to
 * any client. Unknown fields are ignored.
 *
 * @param agentId         the registered agent id
 * @param agentName       the human-readable agent name
 * @param ownerType       the ownership class (e.g. {@code BANK_OWNED})
 * @param owningOrgId     the owning organisation id (may be {@code null})
 * @param credentialValue the issued secret credential - returned only once; never logged
 * @param credentialState the lifecycle state of the credential
 * @param expiresAt       when the credential expires, as an ISO-8601 instant string (may be {@code null})
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record IssuedAgent(
        String agentId,
        String agentName,
        String ownerType,
        String owningOrgId,
        String credentialValue,
        String credentialState,
        String expiresAt) {
}
