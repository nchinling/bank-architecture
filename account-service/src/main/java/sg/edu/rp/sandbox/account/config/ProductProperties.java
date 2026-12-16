package sg.edu.rp.sandbox.account.config;

import java.math.BigDecimal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

/**
 * Strongly-typed binding for the {@code products.*} configuration keys.
 *
 * <p>Per Scope Decision 9 and Requirements 1, 3.10 and 4.3, every tunable product
 * value (the Treasures eligibility threshold, each card's default credit limit and
 * reward type, and the catalogue metadata for the new deposit types) is
 * configuration-driven rather than hard-coded in business logic. Defaults are the
 * sandbox demo values and are env-overridable through {@code application.yml}
 * placeholders, mirroring the {@code AiProperties} style used by ai-assistant-service.
 *
 * <ul>
 *   <li>{@link Treasures#getEligibilityThreshold()} feeds the Treasures eligibility
 *       decision (Req 1.4, 3.10).</li>
 *   <li>{@link #getCards()} supplies each card's product code, display name, reward
 *       type and default credit limit (Req 4.2, 4.3).</li>
 *   <li>{@link #getDeposit()} supplies the catalogue metadata for the INVESTMENT and
 *       TREASURES deposit types (Req 1.1, 1.2).</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "products")
public class ProductProperties {

    @NestedConfigurationProperty
    private Treasures treasures = new Treasures();

    @NestedConfigurationProperty
    private Cards cards = new Cards();

    @NestedConfigurationProperty
    private Deposit deposit = new Deposit();

    public Treasures getTreasures() {
        return treasures;
    }

    public void setTreasures(Treasures treasures) {
        this.treasures = treasures;
    }

    public Cards getCards() {
        return cards;
    }

    public void setCards(Cards cards) {
        this.cards = cards;
    }

    public Deposit getDeposit() {
        return deposit;
    }

    public void setDeposit(Deposit deposit) {
        this.deposit = deposit;
    }

    /** Treasures deposit-account tunables. */
    public static class Treasures {
        /**
         * Minimum total qualifying balance required to open a Treasures account, a
         * non-negative SGD {@code DECIMAL(19,2)} amount (Req 1.4, 3.10). Default
         * {@code 100000.00}.
         */
        private BigDecimal eligibilityThreshold = new BigDecimal("100000.00");

        public BigDecimal getEligibilityThreshold() {
            return eligibilityThreshold;
        }

        public void setEligibilityThreshold(BigDecimal eligibilityThreshold) {
            this.eligibilityThreshold = eligibilityThreshold;
        }
    }

    /** Credit-card product tunables (Req 4.2, 4.3). */
    public static class Cards {
        @NestedConfigurationProperty
        private Card cashback = new Card();

        @NestedConfigurationProperty
        private Card miles = new Card();

        public Card getCashback() {
            return cashback;
        }

        public void setCashback(Card cashback) {
            this.cashback = cashback;
        }

        public Card getMiles() {
            return miles;
        }

        public void setMiles(Card miles) {
            this.miles = miles;
        }
    }

    /**
     * A single credit-card product definition: its product code, display name,
     * reward type ({@code CASHBACK} or {@code MILES}) and the configured default
     * credit limit assigned at issue time (Req 4.2, 4.3).
     */
    public static class Card {
        /** Product code, e.g. {@code CARD_CASHBACK} or {@code CARD_MILES}. */
        private String productCode;

        /** Human-readable catalogue display name. */
        private String displayName;

        /** Reward classification, one of {@code CASHBACK} or {@code MILES}. */
        private String rewardType;

        /**
         * Default credit limit assigned to a newly issued card, an SGD
         * {@code DECIMAL(19,2)} amount in the range 0.01 to 9999999999999999.99
         * (Req 4.3).
         */
        private BigDecimal defaultCreditLimit;

        public String getProductCode() {
            return productCode;
        }

        public void setProductCode(String productCode) {
            this.productCode = productCode;
        }

        public String getDisplayName() {
            return displayName;
        }

        public void setDisplayName(String displayName) {
            this.displayName = displayName;
        }

        public String getRewardType() {
            return rewardType;
        }

        public void setRewardType(String rewardType) {
            this.rewardType = rewardType;
        }

        public BigDecimal getDefaultCreditLimit() {
            return defaultCreditLimit;
        }

        public void setDefaultCreditLimit(BigDecimal defaultCreditLimit) {
            this.defaultCreditLimit = defaultCreditLimit;
        }
    }

    /** New deposit-account catalogue metadata (Req 1.1, 1.2). */
    public static class Deposit {
        @NestedConfigurationProperty
        private DepositProduct investment = new DepositProduct();

        @NestedConfigurationProperty
        private DepositProduct treasures = new DepositProduct();

        public DepositProduct getInvestment() {
            return investment;
        }

        public void setInvestment(DepositProduct investment) {
            this.investment = investment;
        }

        public DepositProduct getTreasures() {
            return treasures;
        }

        public void setTreasures(DepositProduct treasures) {
            this.treasures = treasures;
        }
    }

    /**
     * A single deposit-account product definition for the catalogue: its product
     * code (the {@code account-type} value) and display name.
     */
    public static class DepositProduct {
        /** Product code / account type, e.g. {@code INVESTMENT} or {@code TREASURES}. */
        private String productCode;

        /** Human-readable catalogue display name. */
        private String displayName;

        public String getProductCode() {
            return productCode;
        }

        public void setProductCode(String productCode) {
            this.productCode = productCode;
        }

        public String getDisplayName() {
            return displayName;
        }

        public void setDisplayName(String displayName) {
            this.displayName = displayName;
        }
    }
}
