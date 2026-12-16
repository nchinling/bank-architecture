package sg.edu.rp.sandbox.account.api;

import sg.edu.rp.sandbox.account.domain.CatalogueEntry;

import java.math.BigDecimal;

/**
 * Public view of a single product-catalogue entry (Req 1.2-1.4).
 *
 * <p>Matches the {@code AccountResponse} DTO style: a record with a {@code from()} factory.
 * {@code rewardType} is populated only for credit-card entries ({@code CASHBACK} /
 * {@code MILES}) and {@code eligibilityThreshold} only for the Treasures entry; both are
 * {@code null} for other entries.
 */
public record CatalogueResponse(
        String productCode,
        String displayName,
        String category,
        String rewardType,
        BigDecimal eligibilityThreshold) {

    public static CatalogueResponse from(CatalogueEntry e) {
        return new CatalogueResponse(
                e.productCode(), e.displayName(), e.category(), e.rewardType(), e.eligibilityThreshold());
    }
}
