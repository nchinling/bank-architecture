package sg.edu.rp.sandbox.ai.banking;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import sg.edu.rp.sandbox.ai.bootstrap.AgentBootstrap;
import sg.edu.rp.sandbox.ai.config.AiProperties;
import sg.edu.rp.sandbox.ai.dto.TransferRequest;
import sg.edu.rp.sandbox.ai.dto.TransferResult;
import sg.edu.rp.sandbox.ai.safr.AgentIdentity;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * SAFR "proxy model" {@link BankingApiClient}: routes <strong>every</strong> guarded
 * banking call through SAFR's single proxy endpoint {@code POST /proxy/execute}.
 *
 * <p>In this model SAFR is the single path and the single validation point. For each
 * call the agent sends a proxy request ({@code agentCredential}, {@code userId},
 * {@code mandateRef}, {@code action}, plus {@code transfer}/{@code fromAccount}/
 * {@code accountNumber}/{@code from}/{@code to} as relevant) with the user JWT on the
 * {@code Authorization: Bearer} header. SAFR validates (its four pillars) and, on an
 * APPROVED decision, forwards the call to the bank gateway on-behalf-of and returns
 * the bank payload. The agent therefore hits SAFR exactly once per guarded action -
 * there is no separate validate-then-call double round trip.
 *
 * <p><strong>Active-bean selection.</strong> Annotated
 * {@code @ConditionalOnProperty(name="ai.safr.proxy-enabled", havingValue="true",
 * matchIfMissing=true)} so this is the active {@link BankingApiClient} by default. The
 * legacy {@link GatewayBankingApiClient} is annotated with the inverse condition
 * ({@code havingValue="false"}), so for any value of {@code ai.safr.proxy-enabled}
 * exactly one of the two beans is registered. (No {@code @Primary} is used; the
 * web-slice test supplies its own {@code @Primary} stub to win autowiring.)
 *
 * <p><strong>userId derivation.</strong> SAFR validates the mandate against
 * {@code userId} (the JWT subject) and independently verifies the forwarded bearer.
 * {@link BankingApiClient} methods only carry an {@link AccessToken}, not the parsed
 * subject, so this client decodes the {@code sub} claim directly from the JWT payload
 * segment ({@link #extractSubject(String)}) purely to populate {@code userId}. This is
 * an <em>unverified</em> decode (no signature check) used solely as a string; SAFR and
 * the bank remain the authorities that verify the token. If {@code sub} cannot be
 * extracted, {@code userId} is sent as {@code null} so SAFR fails closed
 * (MANDATE_MISSING).
 *
 * <p><strong>Timeouts.</strong> Connect timeout 5s. The read timeout must accommodate
 * both SAFR's own validation AND the forwarded bank round trip, so it is set to
 * {@code max(validationTimeout, 20s)} (the validation timeout is first clamped to the
 * documented 1..30s bound, default 5s). A tighter per-validation bound is not applied
 * here because, unlike the old advisor client, a single proxy call now covers both
 * hops.
 *
 * <p><strong>Rejection / unavailable surfacing.</strong>
 * <ul>
 *   <li>Reads (profile/accounts/account/transactions): a non-APPROVED decision, a
 *       {@code forwarded=false}, an unparseable body, or a transport failure throws a
 *       {@link BankingApiException} so the {@code ToolDispatcher} turns it into a
 *       blocked tool-error result. A SAFR block maps to a 403 naming SAFR and listing
 *       the reason codes; a transport/parse failure maps to 503 {@code SAFR_UNAVAILABLE}.</li>
 *   <li>Transfer ({@link #makeTransfer}): never throws for a SAFR block or an
 *       unavailable SAFR. A block returns {@code TransferResult(403, "REJECTED", ...)}
 *       naming SAFR + reason codes; an unavailable/unparseable/timeout returns
 *       {@code TransferResult(503, "UNAVAILABLE", "...could not be validated...")}; a
 *       forwarded bank result is mapped straight through from {@code bankResult}.</li>
 * </ul>
 *
 * <p>The JWT and the agent credential are never logged.
 */
@Component
@ConditionalOnProperty(name = "ai.safr.proxy-enabled", havingValue = "true", matchIfMissing = true)
public class SafrProxyBankingApiClient implements BankingApiClient {

    private static final Logger log = LoggerFactory.getLogger(SafrProxyBankingApiClient.class);

    /** Lower bound for the configurable validation timeout (documented 1..30 s). */
    private static final long MIN_TIMEOUT_SECONDS = 1;
    /** Upper bound for the configurable validation timeout (documented 1..30 s). */
    private static final long MAX_TIMEOUT_SECONDS = 30;
    /** Default validation timeout when the configured value is absent or out of range. */
    private static final long DEFAULT_TIMEOUT_SECONDS = 5;
    /** Floor for the read timeout so the forwarded bank round trip fits (see class doc). */
    private static final long MIN_READ_TIMEOUT_SECONDS = 20;

    // SAFR proxy action names (match the SAFR contract).
    private static final String ACTION_GET_CUSTOMER_PROFILE = "getCustomerProfile";
    private static final String ACTION_GET_ACCOUNTS = "getAccounts";
    private static final String ACTION_GET_ACCOUNT = "getAccount";
    private static final String ACTION_GET_TRANSACTIONS = "getTransactions";
    private static final String ACTION_TRANSFER = "transfer";

    private final RestClient restClient;
    private final AiProperties properties;
    private final ObjectMapper objectMapper;
    private final AgentIdentity agentIdentity;
    private final AgentBootstrap agentBootstrap;

    public SafrProxyBankingApiClient(AiProperties properties, ObjectMapper objectMapper,
                                     AgentIdentity agentIdentity, AgentBootstrap agentBootstrap) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.agentIdentity = agentIdentity;
        this.agentBootstrap = agentBootstrap;

        long readTimeoutSeconds = Math.max(
                clampTimeoutSeconds(properties.getSafr().getValidationTimeout()),
                MIN_READ_TIMEOUT_SECONDS);

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) Duration.ofSeconds(5).toMillis());
        // The read timeout spans SAFR's validation AND the forwarded bank call, so it is
        // widened to at least 20 s (see class doc) rather than the raw validation timeout.
        factory.setReadTimeout((int) Duration.ofSeconds(readTimeoutSeconds).toMillis());

        this.restClient = RestClient.builder()
                .requestFactory(factory)
                .baseUrl(properties.getSafr().getBaseUrl())
                .build();
    }

    // ---- reads (throw a BankingApiException on block / unavailable) ---------

    @Override
    public CustomerProfile getCustomerProfile(AccessToken token) {
        ProxyResponse response = executeRead(token, requestFor(token, ACTION_GET_CUSTOMER_PROFILE));
        return convert(response.bankResult(), CustomerProfile.class);
    }

    @Override
    public List<Account> getAccounts(AccessToken token) {
        ProxyResponse response = executeRead(token, requestFor(token, ACTION_GET_ACCOUNTS));
        Account[] accounts = convert(response.bankResult(), Account[].class);
        return accounts == null ? List.of() : Arrays.asList(accounts);
    }

    @Override
    public Account getAccount(AccessToken token, String accountNumber) {
        ProxyRequest request = requestFor(token, ACTION_GET_ACCOUNT)
                .withAccountNumber(accountNumber);
        ProxyResponse response = executeRead(token, request);
        return convert(response.bankResult(), Account.class);
    }

    @Override
    public List<Transaction> getTransactions(AccessToken token, String accountNumber, String from, String to) {
        ProxyRequest request = requestFor(token, ACTION_GET_TRANSACTIONS)
                .withAccountNumber(accountNumber)
                .withDateRange(from, to);
        ProxyResponse response = executeRead(token, request);
        Transaction[] txns = convert(response.bankResult(), Transaction[].class);
        return txns == null ? List.of() : Arrays.asList(txns);
    }

    // ---- transfer (never throws on block/unavailable; maps to TransferResult) ---

    @Override
    public TransferResult makeTransfer(AccessToken token, TransferRequest request) {
        ProxyRequest.Transfer transfer = new ProxyRequest.Transfer(
                request.amount(), null, request.toAccount(), request.description());
        ProxyRequest proxyRequest = requestFor(token, ACTION_TRANSFER)
                .withTransfer(transfer)
                .withFromAccount(request.fromAccount());

        ProxyResponse response;
        try {
            response = post(token, proxyRequest);
        } catch (ResourceAccessException ex) {
            // Timeout / connection failure: fail closed, surface as a non-exception outcome.
            log.warn("SAFR proxy transfer could not be reached: {}", ex.getClass().getSimpleName());
            return unavailableTransfer();
        } catch (RestClientException ex) {
            // Any other client-level failure (e.g. gateway error during forwarding): fail closed.
            log.warn("SAFR proxy transfer failed: {}", ex.getClass().getSimpleName());
            return unavailableTransfer();
        }

        if (response == null) {
            return unavailableTransfer();
        }
        if (!response.isApproved() || !response.forwarded()) {
            // SAFR blocked the transfer (or did not forward): a clean non-exception outcome
            // consistent with how a 4xx is surfaced today.
            return new TransferResult(403, "REJECTED",
                    "Your transfer was blocked by SAFR and was not executed. Reason code(s): "
                            + String.join(", ", response.reasonCodes()) + ".");
        }
        TransferResult mapped = convert(response.bankResult(), TransferResult.class);
        if (mapped == null) {
            // APPROVED + forwarded but an unparseable bank payload: fail closed.
            return unavailableTransfer();
        }
        return mapped;
    }

    private static TransferResult unavailableTransfer() {
        return new TransferResult(503, "UNAVAILABLE",
                "Your transfer could not be validated by SAFR and was not executed. Please try again.");
    }

    // ---- shared proxy call + read error mapping -----------------------------

    /**
     * Execute a read via the proxy and return the approved+forwarded response, or throw
     * a {@link BankingApiException} that the dispatcher turns into a blocked tool-error:
     * 403 (named SAFR + reason codes) for a block, 503 {@code SAFR_UNAVAILABLE} for a
     * transport/parse failure or a {@code forwarded=false}/non-approved response.
     */
    private ProxyResponse executeRead(AccessToken token, ProxyRequest request) {
        ProxyResponse response;
        try {
            response = post(token, request);
        } catch (ResourceAccessException ex) {
            log.warn("SAFR proxy read could not be reached: {}", ex.getClass().getSimpleName());
            throw unavailableException();
        } catch (RestClientException ex) {
            log.warn("SAFR proxy read failed: {}", ex.getClass().getSimpleName());
            throw unavailableException();
        }

        if (response == null) {
            throw unavailableException();
        }
        if (!response.isApproved() || !response.forwarded()) {
            // A parseable SAFR block: name SAFR and list the reason codes so the dispatcher
            // surfaces a blocked tool-error result the model can relay (403-style).
            throw new BankingApiException(403, "BLOCKED_BY_SAFR",
                    "The requested action was blocked by SAFR. Reason code(s): "
                            + String.join(", ", response.reasonCodes()) + ".",
                    null);
        }
        return response;
    }

    private static BankingApiException unavailableException() {
        return new BankingApiException(503, "SAFR_UNAVAILABLE",
                "The requested action could not be validated by SAFR and was not completed.", null);
    }

    /** POST the proxy request with the on-behalf-of bearer; returns the parsed response. */
    private ProxyResponse post(AccessToken token, ProxyRequest request) {
        return restClient.post()
                .uri("/proxy/execute")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token.value())
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                // SAFR returns 200 for both APPROVED and REJECTED; a gateway error during
                // forwarding surfaces as a non-200 ApiError body. Do not throw on error
                // status here - let the caller map null/forwarded=false to fail-closed.
                .onStatus(status -> status.isError(), (req, res) -> {
                    throw new RestClientException(
                            "SAFR proxy returned error status " + res.getStatusCode().value());
                })
                .body(ProxyResponse.class);
    }

    /**
     * Build the proxy request for an action. The agent credential now comes from the
     * bootstrapped {@link AgentIdentity} (SAFR issues it once at registration), not from
     * static config: we trigger {@link AgentBootstrap#ensureBootstrapped()} lazily so a
     * SAFR that was unreachable at startup is retried here (Requirement 1.6). If the
     * agent is still not bootstrapped the credential is sent blank and SAFR fails closed
     * (MANDATE/credential invalid). No {@code mandateRef} is sent: SAFR resolves the
     * active mandate by {@code (userId, agentId)}, where {@code userId} is the JWT
     * subject (Requirement 6.2).
     */
    private ProxyRequest requestFor(AccessToken token, String action) {
        agentBootstrap.ensureBootstrapped();
        String credential = agentIdentity.getCredential();
        return new ProxyRequest(
                credential == null ? "" : credential,
                extractSubject(token.value()),
                null,
                action);
    }

    /** Deserialize the {@code bankResult} JSON into the agent's type, or null. */
    private <T> T convert(JsonNode bankResult, Class<T> type) {
        if (bankResult == null || bankResult.isNull()) {
            return null;
        }
        try {
            return objectMapper.treeToValue(bankResult, type);
        } catch (Exception ex) {
            log.warn("Could not deserialize SAFR-forwarded bankResult into {}", type.getSimpleName());
            return null;
        }
    }

    /**
     * Extract the {@code sub} claim from a JWT by base64url-decoding its payload
     * (middle) segment and reading {@code sub}. This performs <strong>no</strong>
     * signature verification and is used solely to populate the proxy {@code userId};
     * SAFR and the bank independently verify the forwarded bearer. Returns {@code null}
     * if the token is malformed or has no {@code sub} (so SAFR fails closed).
     */
    String extractSubject(String jwt) {
        if (jwt == null) {
            return null;
        }
        try {
            String[] segments = jwt.split("\\.");
            if (segments.length < 2) {
                return null;
            }
            byte[] payload = Base64.getUrlDecoder().decode(segments[1]);
            JsonNode node = objectMapper.readTree(new String(payload, StandardCharsets.UTF_8));
            JsonNode sub = node.get("sub");
            if (sub != null && sub.isTextual() && !sub.asText().isBlank()) {
                return sub.asText();
            }
            return null;
        } catch (Exception ex) {
            // Malformed token / payload: no subject available -> fail closed via null.
            return null;
        }
    }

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

    // ---- proxy wire contract (agent's own copy; SAFR shares no code) --------

    /**
     * The request body for SAFR's {@code POST /proxy/execute}. {@code null} fields are
     * omitted. {@code userId} is the unverified JWT subject (see
     * {@link SafrProxyBankingApiClient#extractSubject(String)}). {@code transfer} is set
     * only for {@code action=transfer}; {@code fromAccount} is the transfer source;
     * {@code accountNumber} is set for getAccount/getTransactions; {@code from}/{@code to}
     * are optional ISO dates for getTransactions.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ProxyRequest(
            String agentCredential,
            String userId,
            String mandateRef,
            String action,
            Transfer transfer,
            String fromAccount,
            String accountNumber,
            String from,
            String to) {

        ProxyRequest(String agentCredential, String userId, String mandateRef, String action) {
            this(agentCredential, userId, mandateRef, action, null, null, null, null, null);
        }

        ProxyRequest withAccountNumber(String accountNumber) {
            return new ProxyRequest(agentCredential, userId, mandateRef, action,
                    transfer, fromAccount, accountNumber, from, to);
        }

        ProxyRequest withDateRange(String from, String to) {
            return new ProxyRequest(agentCredential, userId, mandateRef, action,
                    transfer, fromAccount, accountNumber,
                    from != null && !from.isBlank() ? from : null,
                    to != null && !to.isBlank() ? to : null);
        }

        ProxyRequest withTransfer(Transfer transfer) {
            return new ProxyRequest(agentCredential, userId, mandateRef, action,
                    transfer, fromAccount, accountNumber, from, to);
        }

        ProxyRequest withFromAccount(String fromAccount) {
            return new ProxyRequest(agentCredential, userId, mandateRef, action,
                    transfer, fromAccount, accountNumber, from, to);
        }

        /** Transfer details for {@code action=transfer}; matches SAFR's contract. */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        record Transfer(
                BigDecimal amount,
                String currency,
                String destinationAccount,
                String code) {
        }
    }

    /**
     * The response body from SAFR's {@code POST /proxy/execute}:
     * {@code { decision: { outcome, reasons:[{pillar,reasonCode}] }, forwarded, bankResult }}.
     * {@code bankResult} is kept as a raw {@link JsonNode} so each caller deserializes it
     * into its own agent type only when APPROVED+forwarded. Unknown fields are ignored.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record ProxyResponse(
            Decision decision,
            boolean forwarded,
            JsonNode bankResult) {

        boolean isApproved() {
            return decision != null && decision.isApproved();
        }

        List<String> reasonCodes() {
            return decision == null ? List.of() : decision.reasonCodes();
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        record Decision(String outcome, List<Reason> reasons) {
            boolean isApproved() {
                return "APPROVED".equals(outcome);
            }

            List<String> reasonCodes() {
                if (reasons == null) {
                    return List.of();
                }
                return reasons.stream()
                        .filter(r -> r != null && r.reasonCode() != null)
                        .map(Reason::reasonCode)
                        .toList();
            }
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        record Reason(String pillar, String reasonCode) {
        }
    }
}
