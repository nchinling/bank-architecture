package sg.edu.rp.sandbox.ai.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import sg.edu.rp.sandbox.ai.banking.AccessToken;
import sg.edu.rp.sandbox.ai.banking.BankingApiClient;
import sg.edu.rp.sandbox.ai.banking.BankingApiException;
import sg.edu.rp.sandbox.ai.banking.Transaction;
import sg.edu.rp.sandbox.ai.categorize.CategorizationService;
import sg.edu.rp.sandbox.ai.config.AiProperties;
import sg.edu.rp.sandbox.ai.dto.CategorizationResult;
import sg.edu.rp.sandbox.ai.llm.LlmToolCall;
import sg.edu.rp.sandbox.ai.safr.SafrClient;
import sg.edu.rp.sandbox.ai.safr.SafrValidationOutcome;
import sg.edu.rp.sandbox.ai.safr.ValidationRequest;

import java.util.List;

/**
 * Maps a model tool call (name + JSON arguments) to the matching
 * {@link BankingApiClient} / {@link CategorizationService} call.
 *
 * <p>Design guarantees:
 * <ul>
 *   <li>Only Phase 1 read tools are dispatchable; an unknown tool yields a tool
 *       <em>error</em> result (never an exception).</li>
 *   <li>Malformed or missing arguments yield a tool error result, not an
 *       exception, so the loop can continue and the model can re-ask.</li>
 *   <li>Gateway failures ({@link BankingApiException}) are surfaced as tool error
 *       results carrying the plain-language message.</li>
 *   <li><strong>SAFR guard (fail closed)</strong>: every read action is validated by
 *       {@link SafrClient} <em>before</em> the banking gateway is contacted. The gateway
 *       is reached only on a parseable APPROVED decision; a REJECTED or UNAVAILABLE
 *       outcome returns a blocked tool-error result and makes no gateway call
 *       (Requirements 11.6-11.10, 16.6-16.8).</li>
 * </ul>
 *
 * <p><strong>Ordering.</strong> An unknown tool or malformed/missing arguments return a
 * tool error <em>before</em> any SAFR call - there is no point validating a call that
 * cannot be dispatched. A well-formed known read tool is validated with SAFR and only
 * reaches the gateway on APPROVED.
 */
@Component
public class ToolDispatcher {

    private static final Logger log = LoggerFactory.getLogger(ToolDispatcher.class);

    private final ToolRegistry registry;
    private final BankingApiClient bankingApiClient;
    private final CategorizationService categorizationService;
    private final ObjectMapper objectMapper;
    private final SafrClient safrClient;
    private final AiProperties properties;

    public ToolDispatcher(ToolRegistry registry,
                          BankingApiClient bankingApiClient,
                          CategorizationService categorizationService,
                          ObjectMapper objectMapper,
                          SafrClient safrClient,
                          AiProperties properties) {
        this.registry = registry;
        this.bankingApiClient = bankingApiClient;
        this.categorizationService = categorizationService;
        this.objectMapper = objectMapper;
        this.safrClient = safrClient;
        this.properties = properties;
    }

    /**
     * Dispatch one tool call on-behalf-of the given token, guarded by SAFR.
     *
     * @param call    the model's tool call (name + JSON arguments)
     * @param token   the banking access token used for the gateway read, once approved
     * @param subject the verified JWT subject, sent to SAFR as the user identity
     *                (Requirements 16.6). When {@code null} the request still carries a
     *                null userId and fails closed through SAFR like any other read.
     * @return a {@link ToolResult}, always non-null; errors (including SAFR blocks) are
     *         represented as error results rather than thrown exceptions.
     */
    public ToolResult dispatch(LlmToolCall call, AccessToken token, String subject) {
        String name = call.name();
        if (name == null || !registry.isPhase1Tool(name)) {
            return ToolResult.error(call.id(), name,
                    "Unknown or unavailable tool: " + name);
        }

        JsonNode args;
        try {
            String raw = call.arguments();
            args = (raw == null || raw.isBlank())
                    ? objectMapper.createObjectNode()
                    : objectMapper.readTree(raw);
            if (!args.isObject()) {
                return ToolResult.error(call.id(), name, "Tool arguments must be a JSON object.");
            }
        } catch (Exception ex) {
            return ToolResult.error(call.id(), name, "Malformed tool arguments: not valid JSON.");
        }

        // SAFR guard (fail closed). The read action is validated BEFORE any gateway call;
        // only a parseable APPROVED decision proceeds to the switch below (Req 11.6-11.10,
        // 16.6-16.8). For categorizeSpending, SAFR validates the categorizeSpending action
        // exactly once - the model asked for categorizeSpending, so the underlying
        // getTransactions fetch is part of that single approved action and is not validated
        // separately (Req 16.6/16.7).
        SafrValidationOutcome outcome = safrClient.validate(buildReadValidationRequest(name, subject));
        switch (outcome.status()) {
            case APPROVED -> {
                // fall through to the gateway dispatch below (the only path that reads).
            }
            case REJECTED -> {
                // Name SAFR and list every reason code so the model can tell the user
                // why the read was blocked (Requirements 11.8, 12.4).
                return ToolResult.error(call.id(), name,
                        "The requested action " + name + " could not be completed because it was "
                                + "blocked by SAFR. Reason code(s): "
                                + String.join(", ", outcome.reasonCodes()) + ".");
            }
            case UNAVAILABLE -> {
                // Timeout / unreachable / unparseable: could not validate, not completed
                // (Requirements 11.9, 11.10, 12.5).
                return ToolResult.error(call.id(), name,
                        "The requested action " + name + " could not be validated by SAFR and was "
                                + "not completed.");
            }
        }

        try {
            return switch (name) {
                case ToolRegistry.GET_CUSTOMER_PROFILE ->
                        ToolResult.ok(call.id(), name, toJson(bankingApiClient.getCustomerProfile(token)));
                case ToolRegistry.GET_ACCOUNTS ->
                        ToolResult.ok(call.id(), name, toJson(bankingApiClient.getAccounts(token)));
                case ToolRegistry.GET_ACCOUNT -> dispatchGetAccount(call, token, args);
                case ToolRegistry.GET_TRANSACTIONS -> dispatchGetTransactions(call, token, args);
                case ToolRegistry.CATEGORIZE_SPENDING -> dispatchCategorizeSpending(call, token, args);
                default -> ToolResult.error(call.id(), name, "Unhandled tool: " + name);
            };
        } catch (BankingApiException ex) {
            // Surface a plain-language error to the model; do not throw.
            return ToolResult.error(call.id(), name, ex.getMessage());
        } catch (Exception ex) {
            log.warn("Tool {} failed unexpectedly: {}", name, ex.getClass().getSimpleName());
            return ToolResult.error(call.id(), name, "The tool could not be completed.");
        }
    }

    /**
     * Build the SAFR {@link ValidationRequest} for a read action (Requirement 16.6).
     * <ul>
     *   <li>{@code agentCredential} = configured SAFR agent credential (Requirement 16.1)</li>
     *   <li>{@code userId} = the bound JWT {@code subject} (Requirement 16.6)</li>
     *   <li>{@code mandateRef} = configured mandate reference (Requirement 16.6)</li>
     *   <li>{@code action} = the read tool name (e.g. {@code getAccounts})</li>
     *   <li>{@code transfer} = {@code null} - reads carry no amount/destination (Requirement 16.6)</li>
     * </ul>
     */
    private ValidationRequest buildReadValidationRequest(String action, String subject) {
        AiProperties.Safr safr = properties.getSafr();
        return new ValidationRequest(
                safr.getAgentCredential(), subject, safr.getMandateRef(), action, null);
    }

    private ToolResult dispatchGetAccount(LlmToolCall call, AccessToken token, JsonNode args) {
        String accountNumber = requiredString(args, "accountNumber");
        if (accountNumber == null) {
            return ToolResult.error(call.id(), call.name(), "Missing required argument: accountNumber");
        }
        return ToolResult.ok(call.id(), call.name(),
                toJson(bankingApiClient.getAccount(token, accountNumber)));
    }

    private ToolResult dispatchGetTransactions(LlmToolCall call, AccessToken token, JsonNode args) {
        String accountNumber = requiredString(args, "accountNumber");
        if (accountNumber == null) {
            return ToolResult.error(call.id(), call.name(), "Missing required argument: accountNumber");
        }
        String from = optionalString(args, "from");
        String to = optionalString(args, "to");
        List<Transaction> txns = bankingApiClient.getTransactions(token, accountNumber, from, to);
        return ToolResult.ok(call.id(), call.name(), toJson(txns));
    }

    private ToolResult dispatchCategorizeSpending(LlmToolCall call, AccessToken token, JsonNode args) {
        String accountNumber = requiredString(args, "accountNumber");
        if (accountNumber == null) {
            return ToolResult.error(call.id(), call.name(), "Missing required argument: accountNumber");
        }
        String from = optionalString(args, "from");
        String to = optionalString(args, "to");
        List<Transaction> txns = bankingApiClient.getTransactions(token, accountNumber, from, to);
        String period = buildPeriod(from, to);
        CategorizationResult result = categorizationService.categorize(txns, period);
        return ToolResult.ok(call.id(), call.name(), toJson(result));
    }

    private static String buildPeriod(String from, String to) {
        if (from == null && to == null) {
            return "all time";
        }
        return (from != null ? from : "the beginning") + " to " + (to != null ? to : "now");
    }

    private static String requiredString(JsonNode args, String field) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull() || !node.isTextual() || node.asText().isBlank()) {
            return null;
        }
        return node.asText();
    }

    private static String optionalString(JsonNode args, String field) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull() || !node.isTextual() || node.asText().isBlank()) {
            return null;
        }
        return node.asText();
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return "{}";
        }
    }
}
