package sg.edu.rp.sandbox.ai.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import sg.edu.rp.sandbox.ai.banking.AccessToken;
import sg.edu.rp.sandbox.ai.banking.StubBankingApiClient;
import sg.edu.rp.sandbox.ai.categorize.StubCategorizationService;
import sg.edu.rp.sandbox.ai.dto.SpendingCategory;
import sg.edu.rp.sandbox.ai.llm.LlmToolCall;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 5.4 - unit tests for tool argument parsing and dispatch mapping.
 *
 * <p>Proxy model: there is no separate SAFR pre-check. The {@link StubBankingApiClient}
 * is the SAFR-proxy seam, so a returned read models "SAFR approved and forwarded" and a
 * forced error models a SAFR block / unavailable SAFR (surfaced as a tool-error result).
 */
class ToolDispatcherTest {

    private static final String SUBJECT = "user-1";

    private StubBankingApiClient banking;
    private StubCategorizationService categorizer;
    private ToolDispatcher dispatcher;
    private final AccessToken token = AccessToken.of("user-token-abc");

    @BeforeEach
    void setUp() {
        banking = new StubBankingApiClient();
        categorizer = new StubCategorizationService().withFixedCategory(SpendingCategory.FOOD_AND_DINING);
        dispatcher = new ToolDispatcher(new ToolRegistry(), banking, categorizer,
                new ObjectMapper().findAndRegisterModules());
    }

    @Test
    void getAccountsDispatchesToClient() {
        ToolResult result = dispatcher.dispatch(
                new LlmToolCall("c1", "getAccounts", "{}"), token, SUBJECT);

        assertThat(result.error()).isFalse();
        assertThat(result.content()).contains("ACC-1001");
        assertThat(banking.callsSeen()).contains("getAccounts");
        assertThat(banking.lastToken()).isSameAs(token);
    }

    @Test
    void getAccountMapsAccountNumberArg() {
        ToolResult result = dispatcher.dispatch(
                new LlmToolCall("c2", "getAccount", "{\"accountNumber\":\"ACC-1002\"}"), token, SUBJECT);

        assertThat(result.error()).isFalse();
        assertThat(result.content()).contains("ACC-1002");
        assertThat(banking.callsSeen()).contains("getAccount:ACC-1002");
    }

    @Test
    void getTransactionsMapsAccountAndDateRange() {
        ToolResult result = dispatcher.dispatch(
                new LlmToolCall("c3", "getTransactions",
                        "{\"accountNumber\":\"ACC-1001\",\"from\":\"2026-09-01T00:00:00Z\",\"to\":\"2026-09-30T00:00:00Z\"}"),
                token, SUBJECT);

        assertThat(result.error()).isFalse();
        assertThat(result.content()).contains("TXN-1");
        assertThat(banking.callsSeen()).contains("getTransactions:ACC-1001");
    }

    @Test
    void categorizeSpendingFetchesThenCategorizes() {
        ToolResult result = dispatcher.dispatch(
                new LlmToolCall("c4", "categorizeSpending", "{\"accountNumber\":\"ACC-1001\"}"), token, SUBJECT);

        assertThat(result.error()).isFalse();
        assertThat(result.content()).contains("FOOD_AND_DINING");
        // The dispatcher fetched transactions first, then handed them to the categorizer.
        assertThat(banking.callsSeen()).contains("getTransactions:ACC-1001");
        assertThat(categorizer.lastInput()).isNotEmpty();
    }

    @Test
    void malformedArgsProduceToolErrorNotException() {
        ToolResult result = dispatcher.dispatch(
                new LlmToolCall("c5", "getAccount", "{ this is not json"), token, SUBJECT);

        assertThat(result.error()).isTrue();
        assertThat(result.content()).containsIgnoringCase("malformed");
    }

    @Test
    void missingRequiredArgProducesToolError() {
        ToolResult result = dispatcher.dispatch(
                new LlmToolCall("c6", "getAccount", "{}"), token, SUBJECT);

        assertThat(result.error()).isTrue();
        assertThat(result.content()).contains("accountNumber");
    }

    @Test
    void unknownToolProducesToolError() {
        ToolResult result = dispatcher.dispatch(
                new LlmToolCall("c7", "makeTransfer", "{\"amount\":100}"), token, SUBJECT);

        assertThat(result.error()).isTrue();
        assertThat(result.content()).containsIgnoringCase("unknown");
        // The money-moving tool was never dispatched to the banking client.
        assertThat(banking.callsSeen()).isEmpty();
    }

    @Test
    void gatewayFailureBecomesToolErrorNotException() {
        banking.forceStatus(403, "FORBIDDEN", "That account isn't one of yours.");
        ToolResult result = dispatcher.dispatch(
                new LlmToolCall("c8", "getAccount", "{\"accountNumber\":\"ACC-9999\"}"), token, SUBJECT);

        assertThat(result.error()).isTrue();
        assertThat(result.content()).contains("isn't one of yours");
    }

    /**
     * Proxy model: a SAFR rejection on a read is modelled by the SAFR-proxy banking stub
     * throwing a 403 that names SAFR and lists the reason codes (the proxy client's
     * BLOCKED_BY_SAFR mapping). The dispatcher turns it into a blocked tool-error result.
     */
    @Test
    void safrBlockedReadBecomesBlockedToolError() {
        banking.forceStatus(403, "BLOCKED_BY_SAFR",
                "The requested action was blocked by SAFR. Reason code(s): MANDATE_MISSING.");
        ToolResult result = dispatcher.dispatch(
                new LlmToolCall("c9", "getAccounts", "{}"), token, SUBJECT);

        assertThat(result.error()).isTrue();
        assertThat(result.content()).contains("blocked by SAFR");
        assertThat(result.content()).contains("MANDATE_MISSING");
    }

    /**
     * Proxy model: an unavailable SAFR on a read is modelled by the proxy banking stub
     * throwing 503 SAFR_UNAVAILABLE; the dispatcher surfaces a blocked tool-error result.
     */
    @Test
    void safrUnavailableReadBecomesBlockedToolError() {
        banking.forceStatus(503, "SAFR_UNAVAILABLE",
                "The requested action could not be validated by SAFR and was not completed.");
        ToolResult result = dispatcher.dispatch(
                new LlmToolCall("c10", "getAccounts", "{}"), token, SUBJECT);

        assertThat(result.error()).isTrue();
        assertThat(result.content()).contains("could not be validated by SAFR");
    }
}
