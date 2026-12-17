package sg.edu.rp.sandbox.ai.safr;

import java.util.ArrayList;
import java.util.List;

/**
 * Test fixture {@link SafrClient}: subclasses the real client via its protected
 * seam constructor (so no {@link org.springframework.web.client.RestClient} is
 * built and no network I/O happens) and overrides {@link #validate(ValidationRequest)}
 * to return a configurable {@link SafrValidationOutcome}.
 *
 * <p>Mirrors {@code StubBankingApiClient}. The default outcome is
 * {@link SafrValidationOutcome#approved()} so existing confirmation tests, which
 * assert that a confirmed + verified transfer reaches {@code makeTransfer}, keep
 * passing: SAFR approving is the precondition for the gateway call. Tests that
 * exercise the fail-closed branches force a REJECTED or UNAVAILABLE outcome.
 *
 * <p>It records every {@link ValidationRequest} it was asked to validate so tests
 * can assert the subject binding and field mapping.
 */
public class StubSafrClient extends SafrClient {

    private final List<ValidationRequest> requestsSeen = new ArrayList<>();
    private SafrValidationOutcome outcome = SafrValidationOutcome.approved();

    public StubSafrClient() {
        super();
    }

    /** Force the outcome returned by {@link #validate(ValidationRequest)}. */
    public StubSafrClient withOutcome(SafrValidationOutcome outcome) {
        this.outcome = outcome;
        return this;
    }

    public StubSafrClient approve() {
        return withOutcome(SafrValidationOutcome.approved());
    }

    public StubSafrClient reject(List<String> reasonCodes) {
        return withOutcome(SafrValidationOutcome.rejected(reasonCodes));
    }

    public StubSafrClient unavailable() {
        return withOutcome(SafrValidationOutcome.unavailable());
    }

    /** All validation requests passed to {@link #validate}, in order. */
    public List<ValidationRequest> requestsSeen() {
        return List.copyOf(requestsSeen);
    }

    public ValidationRequest lastRequest() {
        return requestsSeen.isEmpty() ? null : requestsSeen.get(requestsSeen.size() - 1);
    }

    public boolean validateWasCalled() {
        return !requestsSeen.isEmpty();
    }

    @Override
    public SafrValidationOutcome validate(ValidationRequest request) {
        requestsSeen.add(request);
        return outcome;
    }
}
