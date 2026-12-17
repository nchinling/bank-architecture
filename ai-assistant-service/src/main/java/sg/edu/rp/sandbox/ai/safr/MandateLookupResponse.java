package sg.edu.rp.sandbox.ai.safr;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * The agent's own copy of SAFR's mandate-lookup response, deserialized from
 * {@code GET /admin/mandates?userId=&agentId=}. When {@link #active()} is
 * {@code true}, {@link #mandate()} describes the active mandate; otherwise
 * {@code mandate} is {@code null}. Unknown fields are ignored.
 *
 * @param active  whether the user has an active mandate for the agent
 * @param mandate the active mandate when {@code active}, otherwise {@code null}
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MandateLookupResponse(
        boolean active,
        MandateView mandate) {
}
