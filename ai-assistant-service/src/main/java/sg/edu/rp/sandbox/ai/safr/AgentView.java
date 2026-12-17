package sg.edu.rp.sandbox.ai.safr;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * The agent's own copy of SAFR's agent lookup payload, deserialized from
 * {@code GET /admin/agents/{agentId}}. This service does not depend on the SAFR
 * project, so it keeps its own minimal view. Unknown fields are ignored so SAFR can
 * evolve its payload without breaking this client.
 *
 * @param agentId         the agent's id in SAFR
 * @param agentName       the human-readable agent name
 * @param ownerType       the ownership class (e.g. {@code BANK_OWNED})
 * @param owningOrgId     the owning organisation id (may be {@code null})
 * @param credentialState the lifecycle state of the agent's credential (never the secret)
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AgentView(
        String agentId,
        String agentName,
        String ownerType,
        String owningOrgId,
        String credentialState) {
}
