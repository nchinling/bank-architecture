package sg.edu.rp.sandbox.account.domain;

import java.math.BigDecimal;

/**
 * The domain shape of a single product-catalogue entry (Req 1.2-1.4).
 *
 * <p>The catalogue is a small, fixed, configuration-driven set (exactly four entries,
 * Req 1.1) built by {@code CatalogueService} from {@code ProductProperties}; it is not a
 * persisted entity. Each entry carries a non-empty product code and display name and a
 * {@code category} in {@code {DEPOSIT_ACCOUNT, CREDIT_CARD}}. {@code rewardType} is present
 * only for credit-card entries ({@code CASHBACK} / {@code MILES}, Req 1.3) and
 * {@code eligibilityThreshold} is present only for the Treasures deposit entry (a
 * non-negative SGD {@code DECIMAL(19,2)} amount, Req 1.4); both are {@code null} otherwise.
 *
 * @param productCode          non-empty product code, e.g. INVESTMENT, TREASURES,
 *                             CARD_CASHBACK, CARD_MILES
 * @param displayName          non-empty human-readable catalogue name
 * @param category             one of {@code DEPOSIT_ACCOUNT} or {@code CREDIT_CARD}
 * @param rewardType           {@code CASHBACK}/{@code MILES} for cards, otherwise {@code null}
 * @param eligibilityThreshold the Treasures eligibility threshold, otherwise {@code null}
 */
public record CatalogueEntry(
        String productCode,
        String displayName,
        String category,
        String rewardType,
        BigDecimal eligibilityThreshold) {

    /** Category value for the new deposit-account products (INVESTMENT, TREASURES). */
    public static final String CATEGORY_DEPOSIT_ACCOUNT = "DEPOSIT_ACCOUNT";

    /** Category value for the credit-card products (Cashback, Miles). */
    public static final String CATEGORY_CREDIT_CARD = "CREDIT_CARD";

    /** Builds a deposit-account catalogue entry (no reward type, no threshold). */
    public static CatalogueEntry depositAccount(String productCode, String displayName) {
        return new CatalogueEntry(productCode, displayName, CATEGORY_DEPOSIT_ACCOUNT, null, null);
    }

    /**
     * Builds the Treasures deposit-account catalogue entry, which additionally carries the
     * configured eligibility threshold (Req 1.4).
     */
    public static CatalogueEntry treasuresAccount(
            String productCode, String displayName, BigDecimal eligibilityThreshold) {
        return new CatalogueEntry(
                productCode, displayName, CATEGORY_DEPOSIT_ACCOUNT, null, eligibilityThreshold);
    }

    /** Builds a credit-card catalogue entry with its reward type (Req 1.3). */
    public static CatalogueEntry creditCard(String productCode, String displayName, String rewardType) {
        return new CatalogueEntry(productCode, displayName, CATEGORY_CREDIT_CARD, rewardType, null);
    }
}
