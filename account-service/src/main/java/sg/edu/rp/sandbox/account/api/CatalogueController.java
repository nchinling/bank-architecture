package sg.edu.rp.sandbox.account.api;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import sg.edu.rp.sandbox.account.service.CatalogueService;
import sg.edu.rp.sandbox.common.error.BusinessException;
import sg.edu.rp.sandbox.security.CurrentUser;

import java.util.List;

/**
 * Product-catalogue endpoint (Req 1). Returns the four new-product catalogue
 * entries (INVESTMENT, TREASURES, CARD_CASHBACK, CARD_MILES).
 *
 * <p>The request must carry a {@code customer_ref} claim on the authenticated
 * token; a valid token without the claim is a {@code NO_CUSTOMER_REF} business
 * error (Req 1.5, 6.4), mirroring {@code AccountController}.
 */
@RestController
@RequestMapping("/catalogue")
public class CatalogueController {

    private final CatalogueService service;
    private final CurrentUser currentUser;

    public CatalogueController(CatalogueService service, CurrentUser currentUser) {
        this.service = service;
        this.currentUser = currentUser;
    }

    /** Returns the four catalogue entries for the authenticated customer (Req 1.1). */
    @GetMapping
    public List<CatalogueResponse> browseCatalogue() {
        requireCustomerRef();
        return service.listCatalogue().stream().map(CatalogueResponse::from).toList();
    }

    private String requireCustomerRef() {
        return currentUser.customerReference()
                .orElseThrow(() -> new BusinessException("NO_CUSTOMER_REF",
                        "Authenticated token has no customer reference"));
    }
}
