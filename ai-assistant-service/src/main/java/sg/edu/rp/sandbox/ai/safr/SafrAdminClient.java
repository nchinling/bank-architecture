package sg.edu.rp.sandbox.ai.safr;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import sg.edu.rp.sandbox.ai.config.AiProperties;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * A {@link RestClient} wrapper around SAFR's <strong>admin</strong> surface
 * ({@code /admin/agents}, {@code /admin/mandates}), used by this service as the
 * trusted consent broker. The base URL is {@code ai.safr.base-url} (shared with the
 * validate/proxy surface; it already includes {@code /api/v1}).
 *
 * <p><strong>Auth.</strong> SAFR's admin surface has no authentication in v1: it is a
 * trusted internal caller relationship (only this backend reaches it; the browser
 * never does, per Requirement 7.1). No {@code Authorization} header is attached here.
 *
 * <p><strong>Error model.</strong> A SAFR {@code 404} on agent lookup is a normal,
 * expected "not found" and maps to {@link Optional#empty()}; every other unexpected
 * status, an unparseable/unexpected body, or a transport failure
 * ({@link ResourceAccessException} / {@link RestClientException}, i.e. connection
 * refused or timeout) maps to a {@link SafrAdminException}. The agent credential
 * returned by {@link #registerAgent} is never logged.
 */
@Component
public class SafrAdminClient {

    private static final Logger log = LoggerFactory.getLogger(SafrAdminClient.class);

    private static final String OWNER_TYPE_BANK = "BANK_OWNED";

    private final RestClient restClient;

    public SafrAdminClient(AiProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) Duration.ofSeconds(5).toMillis());
        factory.setReadTimeout((int) Duration.ofSeconds(15).toMillis());
        this.restClient = RestClient.builder()
                .requestFactory(factory)
                .baseUrl(properties.getSafr().getBaseUrl())
                .build();
    }

    /**
     * Look up an agent by id: {@code GET /admin/agents/{id}}. A {@code 404} means the
     * agent is not registered and returns {@link Optional#empty()}; a {@code 200}
     * returns the parsed {@link AgentView}; any other error throws
     * {@link SafrAdminException}.
     */
    public Optional<AgentView> findAgent(String agentId) {
        try {
            AgentView view = restClient.get()
                    .uri("/admin/agents/{id}", agentId)
                    .retrieve()
                    .onStatus(status -> status.value() == HttpStatus.NOT_FOUND.value(),
                            (req, res) -> { throw new NotFound(); })
                    .onStatus(status -> status.isError(), (req, res) -> {
                        throw new SafrAdminException(
                                "SAFR agent lookup returned status " + res.getStatusCode().value());
                    })
                    .body(AgentView.class);
            return Optional.ofNullable(view);
        } catch (NotFound nf) {
            return Optional.empty();
        } catch (SafrAdminException ex) {
            throw ex;
        } catch (ResourceAccessException ex) {
            throw unreachable("agent lookup", ex);
        } catch (RestClientException ex) {
            throw failed("agent lookup", ex);
        }
    }

    /**
     * Register a new bank-owned agent: {@code POST /admin/agents}. On {@code 201}
     * returns the {@link IssuedAgent} carrying the one-time credential; any error
     * throws {@link SafrAdminException}. The returned credential is never logged.
     */
    public IssuedAgent registerAgent(String agentId, String agentName) {
        try {
            IssuedAgent issued = restClient.post()
                    .uri("/admin/agents")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new RegisterAgentBody(agentId, agentName, OWNER_TYPE_BANK))
                    .retrieve()
                    .onStatus(status -> status.isError(), (req, res) -> {
                        throw new SafrAdminException(
                                "SAFR agent registration returned status " + res.getStatusCode().value());
                    })
                    .body(IssuedAgent.class);
            if (issued == null || issued.credentialValue() == null || issued.credentialValue().isBlank()) {
                throw new SafrAdminException("SAFR agent registration returned no credential");
            }
            return issued;
        } catch (SafrAdminException ex) {
            throw ex;
        } catch (ResourceAccessException ex) {
            throw unreachable("agent registration", ex);
        } catch (RestClientException ex) {
            throw failed("agent registration", ex);
        }
    }

    /**
     * Set (upsert) the agent's boundary policy: {@code PUT /admin/agents/{id}/boundary}
     * with {@code {allowedActions, dailyLimit, perTransactionLimit}}. Idempotent; any
     * error throws {@link SafrAdminException}.
     */
    public void putBoundary(String agentId, List<String> actions, BigDecimal perTx, BigDecimal daily) {
        try {
            restClient.put()
                    .uri("/admin/agents/{id}/boundary", agentId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new BoundaryBody(actions, daily, perTx))
                    .retrieve()
                    .onStatus(status -> status.isError(), (req, res) -> {
                        throw new SafrAdminException(
                                "SAFR boundary update returned status " + res.getStatusCode().value());
                    })
                    .toBodilessEntity();
        } catch (SafrAdminException ex) {
            throw ex;
        } catch (ResourceAccessException ex) {
            throw unreachable("boundary update", ex);
        } catch (RestClientException ex) {
            throw failed("boundary update", ex);
        }
    }

    /**
     * Whether the user has an active mandate for the agent:
     * {@code GET /admin/mandates?userId=&agentId=}. Returns {@code false} on a null
     * body. Query params are URL-encoded by the URI builder.
     */
    public boolean hasActiveMandate(String userId, String agentId) {
        MandateLookupResponse body = lookupMandate(userId, agentId);
        return body != null && body.active();
    }

    /**
     * The id of the user's active mandate for the agent, or {@link Optional#empty()}
     * when there is none. Uses the same lookup as {@link #hasActiveMandate}.
     */
    public Optional<String> findActiveMandateId(String userId, String agentId) {
        MandateLookupResponse body = lookupMandate(userId, agentId);
        if (body != null && body.active() && body.mandate() != null
                && body.mandate().mandateId() != null) {
            return Optional.of(body.mandate().mandateId());
        }
        return Optional.empty();
    }

    /**
     * The user's active mandate for the agent, or {@link Optional#empty()} when there
     * is none. Uses the same lookup as {@link #hasActiveMandate}; exposed so the consent
     * status endpoint can surface the mandate expiry on a best-effort basis.
     */
    public Optional<MandateView> findActiveMandate(String userId, String agentId) {
        MandateLookupResponse body = lookupMandate(userId, agentId);
        if (body != null && body.active() && body.mandate() != null) {
            return Optional.of(body.mandate());
        }
        return Optional.empty();
    }

    private MandateLookupResponse lookupMandate(String userId, String agentId) {
        try {
            return restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/admin/mandates")
                            .queryParam("userId", userId)
                            .queryParam("agentId", agentId)
                            .build())
                    .retrieve()
                    .onStatus(status -> status.isError(), (req, res) -> {
                        throw new SafrAdminException(
                                "SAFR mandate lookup returned status " + res.getStatusCode().value());
                    })
                    .body(MandateLookupResponse.class);
        } catch (SafrAdminException ex) {
            throw ex;
        } catch (ResourceAccessException ex) {
            throw unreachable("mandate lookup", ex);
        } catch (RestClientException ex) {
            throw failed("mandate lookup", ex);
        }
    }

    /**
     * Sign a consent mandate: {@code POST /admin/mandates} with
     * {@code {userId, agentId, actions, subjects, expiresAt}}. On a created mandate
     * ({@code 201} body carrying a {@code mandateId}) returns the mandate id. If SAFR
     * returns a non-created decision body (e.g. a rejection with no {@code mandateId}),
     * throws {@link SafrAdminException} so the caller fails closed.
     */
    public String signMandate(String userId, String agentId, List<String> actions,
                              List<String> subjects, Instant expiresAt) {
        try {
            MandateView created = restClient.post()
                    .uri("/admin/mandates")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new SignMandateBody(userId, agentId, actions, subjects,
                            expiresAt == null ? null : expiresAt.toString()))
                    .retrieve()
                    .onStatus(status -> status.isError(), (req, res) -> {
                        throw new SafrAdminException(
                                "SAFR mandate signing returned status " + res.getStatusCode().value());
                    })
                    .body(MandateView.class);
            if (created == null || created.mandateId() == null || created.mandateId().isBlank()) {
                throw new SafrAdminException(
                        "SAFR did not create a mandate (no mandateId in response); consent rejected");
            }
            return created.mandateId();
        } catch (SafrAdminException ex) {
            throw ex;
        } catch (ResourceAccessException ex) {
            throw unreachable("mandate signing", ex);
        } catch (RestClientException ex) {
            throw failed("mandate signing", ex);
        }
    }

    /**
     * Revoke the user's active mandate for the agent. There is no revoke-by-pair in
     * SAFR, so this looks up the active mandate id and, if present,
     * {@code DELETE /admin/mandates/{id}} (SAFR's delete is idempotent / {@code 204}).
     * A no-op when the user has no active mandate (idempotent revoke).
     */
    public void revokeByUser(String userId, String agentId) {
        findActiveMandateId(userId, agentId).ifPresent(this::deleteMandate);
    }

    private void deleteMandate(String mandateId) {
        try {
            restClient.delete()
                    .uri("/admin/mandates/{id}", mandateId)
                    .retrieve()
                    .onStatus(status -> status.isError()
                            && status.value() != HttpStatus.NOT_FOUND.value(), (req, res) -> {
                        throw new SafrAdminException(
                                "SAFR mandate delete returned status " + res.getStatusCode().value());
                    })
                    .toBodilessEntity();
        } catch (SafrAdminException ex) {
            throw ex;
        } catch (ResourceAccessException ex) {
            throw unreachable("mandate delete", ex);
        } catch (RestClientException ex) {
            throw failed("mandate delete", ex);
        }
    }

    private SafrAdminException unreachable(String op, Exception cause) {
        log.warn("SAFR admin {} could not be reached: {}", op, cause.getClass().getSimpleName());
        return new SafrAdminException("SAFR admin " + op + " could not be reached", cause);
    }

    private SafrAdminException failed(String op, Exception cause) {
        log.warn("SAFR admin {} failed: {}", op, cause.getClass().getSimpleName());
        return new SafrAdminException("SAFR admin " + op + " failed", cause);
    }

    /** Internal marker to translate a 404 agent lookup into {@link Optional#empty()}. */
    private static final class NotFound extends RuntimeException {
        private NotFound() {
            super(null, null, false, false);
        }
    }

    // ---- request bodies (agent's own copies; SAFR shares no code) -----------

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record RegisterAgentBody(String agentId, String agentName, String ownerType) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record BoundaryBody(List<String> allowedActions, BigDecimal dailyLimit,
                                BigDecimal perTransactionLimit) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record SignMandateBody(String userId, String agentId, List<String> actions,
                                   List<String> subjects, String expiresAt) {
    }
}
