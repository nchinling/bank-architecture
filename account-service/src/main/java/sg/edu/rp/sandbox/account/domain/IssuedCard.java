package sg.edu.rp.sandbox.account.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * A credit card issued to a customer (identified by {@code customerRef}).
 * The {@code cardRef} is stored in full; masking happens only on output, never at rest.
 * {@code creditLimit} uses {@link BigDecimal} / DECIMAL to avoid floating-point money errors.
 */
@Entity
@Table(name = "issued_cards")
public class IssuedCard {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "card_ref", nullable = false, unique = true, updatable = false)
    private String cardRef;

    @Column(name = "customer_ref", nullable = false, updatable = false)
    private String customerRef;

    @Column(name = "product_code", nullable = false, updatable = false)
    private String productCode;

    @Column(name = "reward_type", nullable = false, updatable = false)
    private String rewardType;

    @Column(name = "credit_limit", nullable = false, precision = 19, scale = 2)
    private BigDecimal creditLimit;

    @Column(nullable = false)
    private String status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected IssuedCard() {
        // for JPA
    }

    public IssuedCard(String cardRef, String customerRef, String productCode,
                      String rewardType, BigDecimal creditLimit, String status) {
        this.cardRef = cardRef;
        this.customerRef = customerRef;
        this.productCode = productCode;
        this.rewardType = rewardType;
        this.creditLimit = creditLimit;
        this.status = status;
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getCardRef() {
        return cardRef;
    }

    public String getCustomerRef() {
        return customerRef;
    }

    public String getProductCode() {
        return productCode;
    }

    public String getRewardType() {
        return rewardType;
    }

    public BigDecimal getCreditLimit() {
        return creditLimit;
    }

    public String getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
