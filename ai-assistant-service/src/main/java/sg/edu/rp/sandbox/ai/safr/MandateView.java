package sg.edu.rp.sandbox.ai.safr;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * The agent's own copy of a SAFR mandate, as nested in a mandate lookup
 * ({@code GET /admin/mandates}) or returned from signing ({@code POST /admin/mandates}).
 * Only the fields this service needs are modelled; unknown fields are ignored.
 *
 * @param mandateId the mandate's unique id (used to revoke by id)
 * @param userId    the consenting user (JWT subject)
 * @param agentId   the agent the mandate authorizes
 * @param expiresAt when the mandate expires, as an ISO-8601 instant string (may be {@code null})
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MandateView(
        String mandateId,
        String userId,
        String agentId,
        String expiresAt) {
}
