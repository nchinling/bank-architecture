package sg.edu.rp.sandbox.account.api;

/**
 * Request body for opening a deposit account.
 *
 * <p>Deliberately carries ONLY the account type. The owning customer is always
 * resolved from the authenticated token, never from the request; any customer
 * identity a client places in the body is ignored (Req 6.1, 6.3).
 */
public record OpenAccountRequest(String accountType) {
}
