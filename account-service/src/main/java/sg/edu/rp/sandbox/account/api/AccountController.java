package sg.edu.rp.sandbox.account.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import sg.edu.rp.sandbox.account.service.AccountService;
import sg.edu.rp.sandbox.account.service.OpenAccountService;
import sg.edu.rp.sandbox.common.error.BusinessException;
import sg.edu.rp.sandbox.security.CurrentUser;

import java.util.List;

/**
 * Account endpoints. The owning customer is always taken from the authenticated
 * token (never from the request), so callers can only ever see their own accounts.
 */
@RestController
@RequestMapping("/accounts")
public class AccountController {

    private final AccountService service;
    private final OpenAccountService openAccountService;
    private final CurrentUser currentUser;

    public AccountController(AccountService service,
                             OpenAccountService openAccountService,
                             CurrentUser currentUser) {
        this.service = service;
        this.openAccountService = openAccountService;
        this.currentUser = currentUser;
    }

    /**
     * Opens a deposit account for the authenticated customer. The body carries
     * only the account type; the owner is resolved from the token, so any
     * customer field a client sends is ignored (Req 2.1, 2.7, 6.1, 6.3).
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AccountResponse openAccount(@RequestBody OpenAccountRequest request) {
        String ref = requireCustomerRef();
        return openAccountService.open(request.accountType(), ref);
    }

    /** Lists the authenticated customer's accounts. */
    @GetMapping
    public List<AccountResponse> listMyAccounts() {
        String ref = requireCustomerRef();
        return service.listForCustomer(ref).stream().map(AccountResponse::from).toList();
    }

    /** Returns one of the authenticated customer's accounts by number. */
    @GetMapping("/{accountNumber}")
    public ResponseEntity<AccountResponse> getMyAccount(@PathVariable String accountNumber) {
        String ref = requireCustomerRef();
        return ResponseEntity.ok(AccountResponse.from(service.getOwnedAccount(ref, accountNumber)));
    }

    private String requireCustomerRef() {
        return currentUser.customerReference()
                .orElseThrow(() -> new BusinessException("NO_CUSTOMER_REF",
                        "Authenticated token has no customer reference"));
    }
}
