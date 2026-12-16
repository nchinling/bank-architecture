package sg.edu.rp.sandbox.ai.safr;

/**
 * The request the agent sends to the SAFR service to validate a proposed guarded
 * agent action. This is the agent's own copy of SAFR's {@code web/ValidationRequest}
 * contract (Requirements 11.1, 11.6, 16.2, 16.6); this service does not depend on
 * the SAFR project, so the shape is duplicated here as a plain Jackson record.
 *
 * <p>The {@code action} field names one of the six guarded actions: the five reads
 * ({@code getCustomerProfile}, {@code getAccounts}, {@code getAccount},
 * {@code getTransactions}, {@code categorizeSpending}) or {@code transfer}. The
 * {@code transfer} field is populated only when {@code action} is {@code transfer}
 * (Requirement 16.2) and is {@code null} for the five read actions (Requirement 16.6).
 *
 * @param agentCredential the agent's credential presented on every request (Requirement 16.1)
 * @param userId          the user identity (the bound JWT subject, Requirements 16.4, 16.6)
 * @param mandateRef       the agent's configured mandate reference (Requirements 16.2, 16.6)
 * @param action          the guarded action name
 * @param transfer        transfer details for a transfer action, else {@code null}
 */
public record ValidationRequest(
        String agentCredential,
        String userId,
        String mandateRef,
        String action,
        TransferDetails transfer) {
}
