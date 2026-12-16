package sg.edu.rp.sandbox.payment.api;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import sg.edu.rp.sandbox.payment.service.InternalAccountService;

/**
 * Service-to-service endpoints backing the account-service open-account
 * dual-write (Option A). account-service calls {@code POST /internal/accounts}
 * to create a mirror row so internal transfers can operate on a newly opened
 * account (Req 2.2, 3.8), and {@code DELETE /internal/accounts/{accountNumber}}
 * as the idempotent compensating path for the rare "mirror succeeded, local
 * commit failed" case (Req 2.3).
 *
 * <p>These endpoints are <strong>internal only</strong>: they are never exposed
 * through the gateway (no {@code /internal/**} route) and are reachable only on
 * the internal network. Both operations are idempotent on
 * {@code account_number}, so a retried open or delete is safe.
 */
@RestController
@RequestMapping("/internal/accounts")
public class InternalAccountController {

    private final InternalAccountService service;

    public InternalAccountController(InternalAccountService service) {
        this.service = service;
    }

    /**
     * Idempotently creates a mirror account row. Returns 201 when a new row is
     * created and 200 when a matching row already existed, so a retried open
     * never produces a duplicate.
     */
    @Operation(summary = "Create a mirror account (internal)",
            description = "Service-to-service: creates the payment-service mirror row for a newly opened "
                    + "account. Idempotent on account number (repeat returns 200). Not exposed via the gateway.")
    @PostMapping
    public ResponseEntity<Void> createMirror(@Valid @RequestBody InternalAccountRequest request) {
        boolean existed = service.existsByAccountNumber(request.accountNumber());
        service.createMirror(request.accountNumber(), request.customerRef(),
                request.currency(), request.balance());
        return ResponseEntity.status(existed ? HttpStatus.OK : HttpStatus.CREATED).build();
    }

    /**
     * Idempotently removes a mirror account row by account number. Absence of a
     * row is treated as success (compensating rollback path).
     */
    @Operation(summary = "Delete a mirror account (internal)",
            description = "Service-to-service: removes a payment-service mirror row by account number. "
                    + "Idempotent (absent row is a no-op). Not exposed via the gateway.")
    @DeleteMapping("/{accountNumber}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMirror(@PathVariable String accountNumber) {
        service.deleteMirror(accountNumber);
    }
}
