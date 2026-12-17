package sg.edu.rp.sandbox.ai.safr;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import sg.edu.rp.sandbox.ai.config.AiProperties;

import java.time.Duration;

/**
 * Thin {@link RestClient} wrapper around the SAFR validation service, mirroring
 * {@link sg.edu.rp.sandbox.ai.banking.GatewayBankingApiClient}. It POSTs a
 * {@link ValidationRequest} to SAFR's {@code /validate} endpoint (the configured
 * base URL already includes {@code /api/v1}, just like the gateway base URL) and
 * resolves the response into a {@link SafrValidationOutcome}.
 *
 * <p><strong>Auth.</strong> SAFR authenticates the agent via the agent credential
 * carried <em>in the request body</em> ({@link ValidationRequest#agentCredential()}),
 * not via the banking bearer token. This client therefore attaches no
 * {@code Authorization} header and never receives the OIDC access token.
 *
 * <p><strong>Fail-closed.</strong> This client never throws for timeout, connection
 * failure, an unparseable body, or a non-approved/invalid response: every such case
 * maps to {@link SafrValidationOutcome#unavailable()} so callers fail closed
 * (Requirements 11.4, 11.5, 11.9, 11.10). Only HTTP 200 with a parseable decision
 * yields {@code APPROVED} (when {@link SafrDecision#isApproved()}) or
 * {@code REJECTED} (otherwise). The agent credential is never logged.
 */
@Component
public class SafrClient {

    private static final Logger log = LoggerFactory.getLogger(SafrClient.class);

    /** Lower bound for the configurable validation timeout (Requirement 11.4). */
    private static final long MIN_TIMEOUT_SECONDS = 1;
    /** Upper bound for the configurable validation timeout (Requirement 11.4). */
    private static final long MAX_TIMEOUT_SECONDS = 30;
    /** Default validation timeout when the configured value is absent or out of range. */
    private static final long DEFAULT_TIMEOUT_SECONDS = 5;

    private final RestClient restClient;

    /**
     * Seam constructor for tests. A subclass (e.g. a test stub) that overrides
     * {@link #validate(ValidationRequest)} never touches the {@link RestClient}, so it
     * needs no base URL and performs no network I/O. Production code uses the
     * {@link #SafrClient(AiProperties)} constructor, which Spring wires as the single
     * {@code @Component}. Mirrors the {@code BankingApiClient}/{@code StubBankingApiClient}
     * seam used by the orchestrator tests.
     */
    protected SafrClient() {
        this.restClient = null;
    }

    public SafrClient(AiProperties properties) {
        AiProperties.Safr safr = properties.getSafr();

        long readTimeoutSeconds = clampTimeoutSeconds(safr.getValidationTimeout());

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) Duration.ofSeconds(5).toMillis());
        // The read timeout is the agent-enforced validation timeout: a SAFR response
        // slower than this is treated as a timeout and fails closed (Requirement 11.4/11.9).
        factory.setReadTimeout((int) Duration.ofSeconds(readTimeoutSeconds).toMillis());

        this.restClient = RestClient.builder()
                .requestFactory(factory)
                .baseUrl(safr.getBaseUrl())
                .build();
    }

    /**
     * Validate a proposed guarded action with SAFR and resolve the result to a
     * {@link SafrValidationOutcome}. Used by both the transfer confirmation path and
     * the read-dispatch path; the request body already carries the agent credential,
     * user identity, mandate reference, action name, and (for a transfer) the details.
     *
     * @param request the validation request to POST (its {@code agentCredential} is sent, never logged)
     * @return {@code APPROVED} only for a parseable approved decision; {@code REJECTED} with
     *         reason codes for a parseable non-approved decision; {@code UNAVAILABLE} for a
     *         timeout, connection failure, unparseable body, or any other response (fail closed)
     */
    public SafrValidationOutcome validate(ValidationRequest request) {
        try {
            SafrDecision decision = restClient.post()
                    .uri("/validate")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    // Do not throw on error statuses; a non-200/unexpected status is not a
                    // parseable approved decision and therefore fails closed below.
                    .onStatus(status -> status.isError(), (req, res) -> { })
                    .body(SafrDecision.class);

            if (decision == null) {
                // 200 with an empty/unparseable body: not a parseable approved decision.
                log.warn("SAFR validation returned no parseable decision; failing closed");
                return SafrValidationOutcome.unavailable();
            }
            if (decision.isApproved()) {
                return SafrValidationOutcome.approved();
            }
            // Parseable, explicitly-not-approved decision -> clean rejection with its codes.
            if ("REJECTED".equals(decision.outcome())) {
                return SafrValidationOutcome.rejected(decision.reasonCodes());
            }
            // Parseable body but an unexpected/garbage outcome token: fail closed rather than
            // treat it as a clean rejection (Requirements 11.5, 11.10).
            log.warn("SAFR validation returned an unexpected outcome; failing closed");
            return SafrValidationOutcome.unavailable();
        } catch (ResourceAccessException ex) {
            // Timeout or connection failure (read/connect timeout, unreachable host).
            log.warn("SAFR validation could not be reached: {}", ex.getClass().getSimpleName());
            return SafrValidationOutcome.unavailable();
        } catch (RestClientException ex) {
            // Unparseable body or any other client-level failure -> fail closed.
            log.warn("SAFR validation failed: {}", ex.getClass().getSimpleName());
            return SafrValidationOutcome.unavailable();
        }
    }

    /**
     * Clamp the configured validation timeout to the documented 1..30 s bound,
     * falling back to the 5 s default when the configured value is {@code null} or
     * out of range (Requirement 11.4).
     */
    private static long clampTimeoutSeconds(Duration configured) {
        if (configured == null) {
            return DEFAULT_TIMEOUT_SECONDS;
        }
        long seconds = configured.getSeconds();
        if (seconds < MIN_TIMEOUT_SECONDS || seconds > MAX_TIMEOUT_SECONDS) {
            return DEFAULT_TIMEOUT_SECONDS;
        }
        return seconds;
    }
}
