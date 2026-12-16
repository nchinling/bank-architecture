package sg.edu.rp.sandbox.account.service;

import java.util.List;

import org.springframework.stereotype.Service;

import sg.edu.rp.sandbox.account.config.ProductProperties;
import sg.edu.rp.sandbox.account.domain.CatalogueEntry;

/**
 * Builds the product catalogue from configuration (Req 1, Scope Decision 9).
 *
 * <p>The catalogue is derived entirely from {@link ProductProperties}, so Req 1.1 (exactly
 * the four new products INVESTMENT, TREASURES, CARD_CASHBACK and CARD_MILES, excluding the
 * existing SAVINGS and CURRENT deposit types) holds by construction. Each entry is
 * well-formed per Req 1.2-1.4: a non-empty product code and display name, a category in
 * {@code {DEPOSIT_ACCOUNT, CREDIT_CARD}}, a reward type for the cards (Req 1.3) and the
 * eligibility threshold for Treasures (Req 1.4).
 */
@Service
public class CatalogueService {

    private final ProductProperties products;

    public CatalogueService(ProductProperties products) {
        this.products = products;
    }

    /**
     * Returns exactly the four new-product catalogue entries, in the order
     * INVESTMENT, TREASURES, CARD_CASHBACK, CARD_MILES (Req 1.1).
     */
    public List<CatalogueEntry> listCatalogue() {
        ProductProperties.DepositProduct investment = products.getDeposit().getInvestment();
        ProductProperties.DepositProduct treasures = products.getDeposit().getTreasures();
        ProductProperties.Card cashback = products.getCards().getCashback();
        ProductProperties.Card miles = products.getCards().getMiles();

        return List.of(
                CatalogueEntry.depositAccount(
                        investment.getProductCode(), investment.getDisplayName()),
                CatalogueEntry.treasuresAccount(
                        treasures.getProductCode(),
                        treasures.getDisplayName(),
                        products.getTreasures().getEligibilityThreshold()),
                CatalogueEntry.creditCard(
                        cashback.getProductCode(), cashback.getDisplayName(), cashback.getRewardType()),
                CatalogueEntry.creditCard(
                        miles.getProductCode(), miles.getDisplayName(), miles.getRewardType()));
    }
}
