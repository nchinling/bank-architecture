package sg.edu.rp.sandbox.ai.safr;

/**
 * Raised when a call to SAFR's admin surface ({@code /admin/agents}, {@code /admin/mandates})
 * fails in a way the caller cannot recover from locally - an unexpected HTTP status, an
 * unparseable/unexpected body, or a transport failure (connection refused / timeout).
 *
 * <p>Bootstrap treats this as a deferrable failure (retry lazily on next use), and
 * consent operations surface it as a fail-closed error. The agent credential is never
 * included in the message.
 */
public class SafrAdminException extends RuntimeException {

    public SafrAdminException(String message) {
        super(message);
    }

    public SafrAdminException(String message, Throwable cause) {
        super(message, cause);
    }
}
