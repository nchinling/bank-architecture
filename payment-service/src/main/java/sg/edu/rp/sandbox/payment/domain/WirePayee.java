package sg.edu.rp.sandbox.payment.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * A saved payee (payment counterparty) belonging to a single customer. The
 * owning customer is always the authenticated caller; a payee is only ever
 * visible to the customer whose {@code customerRef} it carries.
 */
@Entity
@Table(name = "wire_payees")
public class WirePayee {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "customer_ref", nullable = false, updatable = false)
    private String customerRef;

    @Column(nullable = false)
    private String label;

    @Column(name = "destination_account", nullable = false)
    private String destinationAccount;

    @Column(nullable = false)
    private String currency;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected WirePayee() {
        // for JPA
    }

    public WirePayee(String customerRef, String label, String destinationAccount, String currency) {
        this.customerRef = customerRef;
        this.label = label;
        this.destinationAccount = destinationAccount;
        this.currency = currency;
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getCustomerRef() {
        return customerRef;
    }

    public String getLabel() {
        return label;
    }

    public String getDestinationAccount() {
        return destinationAccount;
    }

    public String getCurrency() {
        return currency;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
