package sg.edu.rp.sandbox.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import com.sun.net.httpserver.HttpServer;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import sg.edu.rp.sandbox.common.error.BusinessException;

/**
 * Task 3.3 (bugfix: internal-mirror-auth-502-fix) — <b>baseline / preservation</b> test for
 * {@link PaymentMirrorRestClient}.
 *
 * <p>Observation-first methodology: this test records the CURRENT (unfixed) behaviour of
 * {@code createMirror(...)} / {@code deleteMirror(...)} so the later observability fix
 * (task 4.2) can be proven to PRESERVE the mapping and the user-safe message. It MUST PASS
 * on the unfixed code and does NOT change production code.
 *
 * <p>Baseline recorded (design Property 2 — Preservation; Property 3 — logging):
 * <ul>
 *   <li>A genuine upstream failure (payment-service returns a real non-2xx) maps to a
 *       {@link BusinessException} with code {@code MIRROR_UNAVAILABLE}.</li>
 *   <li>The user-safe message is unchanged:
 *       <ul>
 *         <li>create: {@code "The account could not be opened right now, please try again."}</li>
 *         <li>delete: {@code "The mirror account could not be removed right now."}</li>
 *       </ul></li>
 *   <li>Current logging seam (captured via a Logback {@link ListAppender}): a single WARN
 *       line per failure that today carries only the exception simple-name and NOT the
 *       upstream HTTP status. Task 4.2 must keep the WARN line + mapping while adding the
 *       status/body detail.</li>
 * </ul>
 *
 * <p>A real failure is produced with a tiny in-process JDK {@link HttpServer} that answers
 * the mirror endpoints with a non-2xx status, so the client's {@link org.springframework.web.client.RestClient}
 * throws a genuine {@code RestClientResponseException} (not a stub). Requirements: 3.6.
 */
class PaymentMirrorRestClientBaselineTest {

    /** Exact user-safe messages the fix must preserve (see {@link PaymentMirrorRestClient}). */
    private static final String CREATE_MESSAGE = "The account could not be opened right now, please try again.";
    private static final String DELETE_MESSAGE = "The mirror account could not be removed right now.";

    private HttpServer server;
    private String baseUrl;

    private Logger clientLogger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void startStubServerAndCaptureLogs() throws IOException {
        // Genuine upstream failure: payment-service is reachable but answers 503 on the
        // mirror endpoints, producing a real RestClientResponseException in the client.
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/accounts", exchange -> {
            byte[] body = "{\"error\":\"mirror boom\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        clientLogger = (Logger) LoggerFactory.getLogger(PaymentMirrorRestClient.class);
        appender = new ListAppender<>();
        appender.start();
        clientLogger.addAppender(appender);
        clientLogger.setLevel(Level.WARN);
    }

    @AfterEach
    void stopStubServerAndDetachLogs() {
        clientLogger.detachAppender(appender);
        if (server != null) {
            server.stop(0);
        }
    }

    private ILoggingEvent onlyWarn() {
        return appender.list.stream()
                .filter(e -> e.getLevel() == Level.WARN)
                .reduce((first, second) -> second) // last WARN
                .orElseThrow(() -> new AssertionError("no WARN log was emitted by the mirror client"));
    }

    @Test
    void createMirrorMapsGenuineUpstreamFailureToMirrorUnavailableWithUnchangedMessage() {
        PaymentMirrorRestClient client = new PaymentMirrorRestClient(baseUrl);

        // Baseline mapping: genuine non-2xx -> BusinessException(MIRROR_UNAVAILABLE), user-safe message.
        assertThatThrownBy(() ->
                client.createMirror("ACC-5001", "cust-1", "SGD", new BigDecimal("0.00")))
                .isInstanceOf(BusinessException.class)
                .hasMessage(CREATE_MESSAGE)
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.throwable(BusinessException.class))
                .extracting(BusinessException::getErrorCode)
                .isEqualTo("MIRROR_UNAVAILABLE");

        // Logging seam: exactly one WARN line naming the account and referencing the
        // failure. After task 4.2's observability fix the WARN line now also carries the
        // upstream HTTP status (the design explicitly anticipated this would flip the stale
        // 503 assertion). The preserved invariants above (MIRROR_UNAVAILABLE mapping + the
        // unchanged user-safe message) are what Property 2 protects; the richer status in
        // the log is the intended Property 3 behaviour.
        ILoggingEvent warn = onlyWarn();
        String line = warn.getFormattedMessage();
        assertThat(line).contains("ACC-5001");
        assertThat(line).contains("failed");
        assertThat(line).contains("status="); // fix: upstream status is now logged
        assertThat(line).contains("503"); // fix: the upstream HTTP status (503) is now present
    }

    @Test
    void deleteMirrorMapsGenuineUpstreamFailureToMirrorUnavailableWithUnchangedMessage() {
        PaymentMirrorRestClient client = new PaymentMirrorRestClient(baseUrl);

        assertThatThrownBy(() -> client.deleteMirror("ACC-5001"))
                .isInstanceOf(BusinessException.class)
                .hasMessage(DELETE_MESSAGE)
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.throwable(BusinessException.class))
                .extracting(BusinessException::getErrorCode)
                .isEqualTo("MIRROR_UNAVAILABLE");

        ILoggingEvent warn = onlyWarn();
        String line = warn.getFormattedMessage();
        assertThat(line).contains("ACC-5001");
        assertThat(line).contains("failed");
        assertThat(line).contains("status="); // fix: upstream status is now logged
        assertThat(line).contains("503"); // fix: the upstream HTTP status (503) is now present
    }
}
