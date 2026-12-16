package sg.edu.rp.sandbox.account.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import sg.edu.rp.sandbox.account.config.ProductProperties;
import sg.edu.rp.sandbox.account.domain.CardRepository;
import sg.edu.rp.sandbox.account.domain.IssuedCard;
import sg.edu.rp.sandbox.common.error.BusinessException;

import java.util.List;
import java.util.UUID;

/**
 * Credit-card application and query logic.
 *
 * <p>All access is scoped to the owning customer: the {@code customerRef} is always the
 * caller's authenticated token claim (never a request-body value), so a caller can only
 * issue, list, or read their own cards (Req 6.1-6.5).
 *
 * <p>Applying for a card validates the product code against the two configured products
 * (Cashback, Miles) -> else {@code UNKNOWN_PRODUCT} (Req 4.1, 4.4); rejects a second card
 * of a product the customer already holds -> {@code DUPLICATE_PRODUCT} (Req 4.5); and
 * issues the card with the configured default credit limit, the product's reward type,
 * status {@code ACTIVE}, a unique {@code card_ref}, owned by the token's customer
 * (Req 4.2, 4.3).
 *
 * <p>Single-card reads apply not-found masking: a card that does not exist and a card
 * owned by another customer both surface as an identical {@code CARD_NOT_FOUND} error
 * carrying no indication of existence (Req 5.5, 6.5).
 */
@Service
public class CardService {

    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String CARD_REF_PREFIX = "CARD-";

    private final CardRepository repository;
    private final ProductProperties productProperties;

    public CardService(CardRepository repository, ProductProperties productProperties) {
        this.repository = repository;
        this.productProperties = productProperties;
    }

    /**
     * Applies for a credit card identified by {@code productCode} on behalf of
     * {@code customerRef} (the token's customer). Validates the product code, rejects a
     * duplicate of the same product, then issues an ACTIVE card with the product's
     * configured default credit limit and reward type and a unique card reference.
     *
     * @throws BusinessException {@code UNKNOWN_PRODUCT} if the product code is not a
     *     configured card product; {@code DUPLICATE_PRODUCT} if the customer already holds
     *     a card of that product.
     */
    @Transactional
    public IssuedCard apply(String customerRef, String productCode) {
        ProductProperties.Card product = resolveProduct(productCode);
        if (product == null) {
            throw new BusinessException("UNKNOWN_PRODUCT",
                    "Unknown card product " + productCode);
        }

        if (repository.existsByCustomerRefAndProductCode(customerRef, product.getProductCode())) {
            throw new BusinessException("DUPLICATE_PRODUCT",
                    "Customer already holds card product " + product.getProductCode());
        }

        IssuedCard card = new IssuedCard(
                generateCardRef(),
                customerRef,
                product.getProductCode(),
                product.getRewardType(),
                product.getDefaultCreditLimit(),
                STATUS_ACTIVE);
        return repository.save(card);
    }

    /**
     * Returns every card owned by {@code customerRef} (empty list when none), scoped to
     * the owner (Req 5.1, 5.2, 6.4).
     */
    @Transactional(readOnly = true)
    public List<IssuedCard> listForCustomer(String customerRef) {
        return repository.findByCustomerRef(customerRef);
    }

    /**
     * Returns a single card by reference, but only if it belongs to {@code customerRef}.
     * Treats "not yours" the same as "not found" to avoid leaking existence (Req 5.5, 6.5).
     *
     * @throws BusinessException {@code CARD_NOT_FOUND} if no such card exists or it is
     *     owned by another customer.
     */
    @Transactional(readOnly = true)
    public IssuedCard getOwnedCard(String customerRef, String cardRef) {
        return repository.findByCardRef(cardRef)
                .filter(c -> c.getCustomerRef().equals(customerRef))
                .orElseThrow(() -> new BusinessException("CARD_NOT_FOUND",
                        "No card " + cardRef + " for the current customer"));
    }

    /**
     * Resolves the configured card product matching {@code productCode}, or {@code null}
     * if it matches neither the Cashback nor the Miles product.
     */
    private ProductProperties.Card resolveProduct(String productCode) {
        if (productCode == null) {
            return null;
        }
        ProductProperties.Card cashback = productProperties.getCards().getCashback();
        if (cashback != null && productCode.equals(cashback.getProductCode())) {
            return cashback;
        }
        ProductProperties.Card miles = productProperties.getCards().getMiles();
        if (miles != null && productCode.equals(miles.getProductCode())) {
            return miles;
        }
        return null;
    }

    /** Generates a unique card reference in the {@code CARD-<uuid>} shape. */
    private String generateCardRef() {
        return CARD_REF_PREFIX + UUID.randomUUID();
    }
}
