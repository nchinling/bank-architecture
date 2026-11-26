package sg.edu.rp.sandbox.payment.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import sg.edu.rp.sandbox.common.error.BusinessException;
import sg.edu.rp.sandbox.payment.domain.WirePayee;
import sg.edu.rp.sandbox.payment.service.PayeeService;
import sg.edu.rp.sandbox.security.CurrentUser;

import java.util.List;

/**
 * Saved-payee endpoints. The owning customer is always taken from the
 * authenticated token (never from the request), so callers can only ever see
 * their own payees.
 */
@RestController
@RequestMapping("/payees")
@SecurityRequirement(name = "bearer-jwt")
public class PayeeController {

    private final PayeeService service;
    private final CurrentUser currentUser;

    public PayeeController(PayeeService service, CurrentUser currentUser) {
        this.service = service;
        this.currentUser = currentUser;
    }

    /** Lists the authenticated customer's saved payees. */
    @Operation(summary = "List saved payees",
            description = "Returns the authenticated customer's saved payees.")
    @GetMapping
    public List<PayeeResponse> listMyPayees() {
        String ref = requireCustomerRef();
        return service.listForCustomer(ref).stream().map(PayeeResponse::from).toList();
    }

    /** Saves a new payee for the authenticated customer. */
    @Operation(summary = "Save a payee",
            description = "Saves a new payee for the authenticated customer. Currency defaults to SGD.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PayeeResponse createPayee(@Valid @RequestBody CreatePayeeRequest request) {
        String ref = requireCustomerRef();
        WirePayee saved = service.create(
                ref, request.label(), request.destinationAccount(), request.currency());
        return PayeeResponse.from(saved);
    }

    /** Deletes one of the authenticated customer's payees by id. */
    @Operation(summary = "Delete a payee",
            description = "Deletes one of the authenticated customer's saved payees by id.")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deletePayee(@PathVariable Long id) {
        String ref = requireCustomerRef();
        service.delete(ref, id);
    }

    private String requireCustomerRef() {
        return currentUser.customerReference()
                .orElseThrow(() -> new BusinessException("NO_CUSTOMER_REF",
                        "Authenticated token has no customer reference"));
    }
}
