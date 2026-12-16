package sg.edu.rp.sandbox.account;

import java.math.BigDecimal;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import sg.edu.rp.sandbox.common.error.BusinessException;

/**
 * Default {@link PaymentMirrorClient}: a thin {@link RestClient} wrapper over
 * payment-service's service-to-service mirror endpoints, targeting the base URL
 * from {@code payment.internal.base-url} (default {@code http://localhost:8085},
 * env-overridable via {@code PAYMENT_INTERNAL_URL}).
 *
 * <p>Follows the existing RestClient conventions in the repo (see
 * {@code GatewayBankingApiClient} in ai-assistant-service): a
 * {@link SimpleClientHttpRequestFactory} with explicit connect/read timeouts and
 * a {@code baseUrl}. Per the open-account dual-write contract (Req 2.3), any
 * non-2xx response or transport error throws a {@link BusinessException} with
 * code {@code MIRROR_UNAVAILABLE} so the enclosing open transaction rolls back
 * with no orphan row. {@code MIRROR_UNAVAILABLE} is mapped to HTTP 502 by the
 * account-service {@code GlobalExceptionHandler}.
 */
@Component
public class PaymentMirrorRestClient implements PaymentMirrorClient {

    private static final Logger log = LoggerFactory.getLogger(PaymentMirrorRestClient.class);

    private static final String MIRROR_UNAVAILABLE = "MIRROR_UNAVAILABLE";

    private final RestClient restClient;

    public PaymentMirrorRestClient(@Value("${payment.internal.base-url:http://localhost:8085}") String baseUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) Duration.ofSeconds(5).toMillis());
        factory.setReadTimeout((int) Duration.ofSeconds(5).toMillis());
        this.restClient = RestClient.builder()
                .requestFactory(factory)
                .baseUrl(baseUrl)
                .build();
    }

    @Override
    public void createMirror(String accountNumber, String customerRef, String currency, BigDecimal balance) {
        try {
            restClient.post()
                    .uri("/internal/accounts")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new MirrorAccountRequest(accountNumber, customerRef, currency, balance))
                    .retrieve()
                    // Any error status becomes a thrown RestClientResponseException,
                    // which rolls back the enclosing open transaction (Req 2.3).
                    .toBodilessEntity();
        } catch (RestClientResponseException ex) {
            // Upstream responded with an HTTP error status: log the status and a bounded
            // response body so the failure is diagnosable, without dumping large/sensitive
            // payloads. Never log request bodies, tokens, or credentials.
            log.warn("Mirror create for account {} failed: status={} body={}",
                    accountNumber, ex.getStatusCode(), boundedBody(ex));
            throw new BusinessException(MIRROR_UNAVAILABLE,
                    "The account could not be opened right now, please try again.");
        } catch (RestClientException ex) {
            // Transport error (timeout, connection refused, ...): no HTTP status available.
            log.warn("Mirror create for account {} failed: {}", accountNumber, ex.getClass().getSimpleName());
            throw new BusinessException(MIRROR_UNAVAILABLE,
                    "The account could not be opened right now, please try again.");
        }
    }

    @Override
    public void deleteMirror(String accountNumber) {
        try {
            restClient.delete()
                    .uri("/internal/accounts/{accountNumber}", accountNumber)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException ex) {
            log.warn("Mirror delete for account {} failed: status={} body={}",
                    accountNumber, ex.getStatusCode(), boundedBody(ex));
            throw new BusinessException(MIRROR_UNAVAILABLE,
                    "The mirror account could not be removed right now.");
        } catch (RestClientException ex) {
            log.warn("Mirror delete for account {} failed: {}", accountNumber, ex.getClass().getSimpleName());
            throw new BusinessException(MIRROR_UNAVAILABLE,
                    "The mirror account could not be removed right now.");
        }
    }

    /** Maximum number of characters of an upstream response body to log. */
    private static final int MAX_BODY_LOG_CHARS = 512;

    /**
     * Returns the upstream response body truncated to {@link #MAX_BODY_LOG_CHARS} characters
     * so logs stay diagnosable without dumping large payloads. Only the response body (never
     * request bodies, tokens, or credentials) is logged.
     */
    private static String boundedBody(RestClientResponseException ex) {
        String body = ex.getResponseBodyAsString();
        if (body == null || body.isEmpty()) {
            return "";
        }
        return body.length() <= MAX_BODY_LOG_CHARS
                ? body
                : body.substring(0, MAX_BODY_LOG_CHARS) + "...(truncated)";
    }

    /**
     * Request body for {@code POST /internal/accounts}, matching payment-service's
     * {@code InternalAccountRequest} shape: {@code accountNumber}, {@code customerRef},
     * {@code currency}, {@code balance}.
     */
    record MirrorAccountRequest(String accountNumber, String customerRef, String currency, BigDecimal balance) {
    }
}
