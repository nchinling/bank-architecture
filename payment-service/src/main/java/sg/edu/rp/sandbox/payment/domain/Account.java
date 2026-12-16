package sg.edu.rp.sandbox.payment.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;

/**
 * Account as seen by the payment service. Mutable balance (debited/credited
 * during a transfer). Uses an optimistic-lock {@code version} to guard against
 * concurrent updates to the same account.
 */
@Entity
@Table(name = "accounts")
public class Account {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "account_number", nullable = false, unique = true)
    private String accountNumber;

    @Column(name = "customer_ref", nullable = false)
    private String customerRef;

    @Column(nullable = false)
    private String currency;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal balance;

    @Column(nullable = false)
    private String status;

    @Version
    private Long version;

    protected Account() {
    }

    /**
     * Creates a mirror account row for the account-service dual-write
     * (open-account flow). Transfers only ever load existing rows, so this
     * constructor exists solely to let the internal mirror endpoint insert a
     * new account without touching the transfer path.
     */
    public Account(String accountNumber, String customerRef, String currency,
                   BigDecimal balance, String status) {
        this.accountNumber = accountNumber;
        this.customerRef = customerRef;
        this.currency = currency;
        this.balance = balance;
        this.status = status;
    }

    public Long getId() {
        return id;
    }

    public String getAccountNumber() {
        return accountNumber;
    }

    public String getCustomerRef() {
        return customerRef;
    }

    public String getCurrency() {
        return currency;
    }

    public BigDecimal getBalance() {
        return balance;
    }

    public String getStatus() {
        return status;
    }

    public void debit(BigDecimal amount) {
        this.balance = this.balance.subtract(amount);
    }

    public void credit(BigDecimal amount) {
        this.balance = this.balance.add(amount);
    }
}
