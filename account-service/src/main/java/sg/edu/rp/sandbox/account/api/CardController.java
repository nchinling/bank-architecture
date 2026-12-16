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
import sg.edu.rp.sandbox.account.service.CardService;
import sg.edu.rp.sandbox.common.error.BusinessException;
import sg.edu.rp.sandbox.security.CurrentUser;

import java.util.List;

/**
 * Credit-card endpoints (Req 4, 5). The owning customer is always taken from the
 * authenticated token (never from the request), so a caller can only ever apply for,
 * list, or read their own cards (Req 6.1-6.5).
 *
 * <p>Every request must carry a {@code customer_ref} claim on the authenticated token;
 * a valid token without the claim is a {@code NO_CUSTOMER_REF} business error
 * (Req 4.7, 5.6, 6.4), mirroring {@code AccountController}/{@code CatalogueController}.
 */
@RestController
@RequestMapping("/cards")
public class CardController {

    private final CardService service;
    private final CurrentUser currentUser;

    public CardController(CardService service, CurrentUser currentUser) {
        this.service = service;
        this.currentUser = currentUser;
    }

    /**
     * Applies for a credit card for the authenticated customer. The body carries only the
     * product code; the owner is resolved from the token, so any customer field a client
     * sends is ignored (Req 4.1, 4.6, 6.2, 6.3). The issued card's {@code cardRef} is
     * masked on output (Req 5.4).
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CardResponse applyForCard(@RequestBody ApplyCardRequest request) {
        String ref = requireCustomerRef();
        return CardResponse.from(service.apply(ref, request.productCode()));
    }

    /**
     * Lists the authenticated customer's issued cards, returning an empty collection when
     * the customer holds none (Req 5.1, 5.2, 6.4).
     */
    @GetMapping
    public List<CardResponse> listMyCards() {
        String ref = requireCustomerRef();
        return service.listForCustomer(ref).stream().map(CardResponse::from).toList();
    }

    /**
     * Returns one of the authenticated customer's cards by reference. A card that is not
     * owned by the caller is indistinguishable from one that does not exist (Req 5.5, 6.5).
     */
    @GetMapping("/{cardRef}")
    public ResponseEntity<CardResponse> getMyCard(@PathVariable String cardRef) {
        String ref = requireCustomerRef();
        return ResponseEntity.ok(CardResponse.from(service.getOwnedCard(ref, cardRef)));
    }

    private String requireCustomerRef() {
        return currentUser.customerReference()
                .orElseThrow(() -> new BusinessException("NO_CUSTOMER_REF",
                        "Authenticated token has no customer reference"));
    }
}
