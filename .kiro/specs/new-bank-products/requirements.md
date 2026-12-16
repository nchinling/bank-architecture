# Requirements Document

## Introduction

This feature expands the RP Digital Bank Sandbox product catalogue beyond the two
existing deposit account types (SAVINGS and CURRENT). It adds two new deposit-style
account types, an **Investment** account and a **Treasures** account positioned for
high-net-worth customers, and two credit card products, a **Cashback Credit Card** and
a **Miles Credit Card**. Customers must be able to browse the available products and
apply to open one via the backend API consumed by an external client, with ownership
always derived from the authenticated token.

The consuming frontend is a separate, external application; this feature delivers only
the backend APIs (product catalogue, apply/open, list issued cards) through the gateway,
and does not include any frontend or UI work.

The sandbox is a demo/educational environment built from Spring Boot microservices
behind a single gateway. Accounts today are read-only in `account-service`
(`listMyAccounts` / `getMyAccount`); there is no create/open endpoint, and the
`account-type` column is a free-form `VARCHAR(20)` seeded with `SAVINGS` and `CURRENT`.
`payment-service` keeps its own `accounts` table (currency, balance, version) seeded
identically so internal transfers are one atomic local transaction. No credit-card
concept exists anywhere today, and account creation (open/apply) does not yet exist in
`account-service`.

Because several design-shaping choices are genuinely ambiguous in the original request,
this document records them as explicit decisions in the "Scope Decisions" section below.
Each decision is marked **[CONFIRM]** where it changes what gets built, and the
requirements that follow reflect the stated default so the spec is complete and testable;
the user can revise any decision and the affected requirements will be updated.

## Scope Decisions (explicit, please review)

The following decisions resolve ambiguities in the request. Defaults are chosen to fit
the sandbox's existing conventions (ownership from token, per-service schema, simulated
nature) and to keep the first iteration focused on the product catalogue plus the
open/apply flow rather than full lifecycle banking.

1. **[CONFIRM] Treasures is a distinct account type, not a customer tier.**
   Default: `TREASURES` is modelled as its own `account-type` value (like `INVESTMENT`),
   gated by an eligibility check at application time rather than a separate
   customer-tier subsystem. Alternative: model a customer tier/segment on the customer
   profile and treat Treasures as a view/benefit of that tier. The default avoids
   introducing a tiering subsystem into `customer-service`.

2. **[CONFIRM] Credit cards are a new domain, separate from deposit accounts.**
   Default: credit cards are a distinct product family (`Credit_Card_Product` +
   `Card_Application` / issued card), not rows in the `accounts` table, because a card
   has a credit limit and outstanding balance semantics that differ from a deposit
   balance. Alternative: overload the `accounts` table with a card-like account type.
   The default keeps deposit-account invariants (and the account-service/payment-service
   dual-write) untouched.

3. **[CONFIRM] Scope is product catalogue + application/opening, not full card
   servicing.** Default: this feature delivers (a) a catalogue of available products and
   (b) the ability to apply for / open a product, producing an opened deposit account or
   an issued card record with its defining attributes (e.g. credit limit, cashback/miles
   reward type). Card spending, statements, repayments, interest, and reward accrual are
   **out of scope** for this iteration. Alternative: include balances/limits/statement
   generation for cards now.

4. **[CONFIRM] New deposit accounts open ACTIVE with a zero balance and are usable by
   existing transfer flows.** Default: opening an Investment or Treasures account writes
   the account in `account-service` and the mirrored row in `payment-service` so existing
   internal transfers keep working. Alternative: open new account types as non-transfer
   (catalogue-only) until a later phase.

5. **[CONFIRM] The AI assistant and transfer flows need no behavioural change for new
   deposit types, and will not gain card tools in this iteration.** Default: because the
   assistant resolves accounts dynamically from `getAccounts` and formats by
   `accountType` string, new deposit types surface automatically; no new AI tool is added
   for cards. Alternative: add card-aware AI tools and prompt guidance now.

6. **[CONFIRM] A customer may hold at most one open account per new deposit type and at
   most one card of each card product.** Default: duplicate open applications for a
   product the customer already holds are rejected. Alternative: allow multiple of the
   same product.

7. **[CONFIRM] Applications are auto-decided synchronously in the sandbox.** Default:
   given the demo nature, an application is evaluated immediately against eligibility
   rules and either approved (product opened/issued) or declined with a reason; there is
   no asynchronous review queue. Alternative: model a pending/under-review state.

8. **[CONFIRM] The consuming frontend is external and out of scope.** Default: this
   feature delivers backend APIs only (product catalogue, apply/open, list issued cards)
   exposed through the Gateway. No reference-app or UI changes are included; a separate,
   external frontend application consumes these APIs. Alternative: build an open-product
   UI inside the reference-app.

9. **[CONFIRM] All product values are configuration-driven, not hard-coded.** Default:
   the Treasures_Eligibility_Threshold and each Credit_Card_Product's default Credit_Limit
   are read from configuration; no specific monetary numbers are baked into business
   logic. The Product_Catalogue remains a backend, config-driven endpoint. Alternative:
   embed fixed thresholds and limits as literals in code.

## Glossary

- **Sandbox**: The RP Digital Bank demo environment of Spring Boot microservices behind the Gateway.
- **Gateway**: The existing single entry point (port 8081, base path `/api/v1`, enforces `X-Sandbox-Key`, rate limiting, and JWT validation).
- **Account_Service**: The existing service (port 8083) that owns deposit accounts and balances.
- **Payment_Service**: The existing service (port 8085) that owns its own mirrored `accounts` table and the transfer ledger.
- **Customer_Ref**: The owning-customer identifier taken from the authenticated token's `customer_ref` claim; never read from the request body.
- **Deposit_Account**: A customer-owned account held in `Account_Service` with an `account-type`, currency, balance, and status. Existing types are SAVINGS and CURRENT.
- **Investment_Account**: A new Deposit_Account type (`account-type = INVESTMENT`) available to any eligible customer.
- **Treasures_Account**: A new Deposit_Account type (`account-type = TREASURES`) positioned for high-net-worth customers and subject to an eligibility threshold.
- **Account_Type**: The string classifying a Deposit_Account; the valid set after this feature is {SAVINGS, CURRENT, INVESTMENT, TREASURES}.
- **Credit_Card_Product**: A catalogue entry describing an offered card, including its product code, display name, and reward type.
- **Cashback_Card**: The Credit_Card_Product with `reward-type = CASHBACK`, display name "Cashback Credit Card".
- **Miles_Card**: The Credit_Card_Product with `reward-type = MILES`, display name "Miles Credit Card".
- **Reward_Type**: The reward classification of a Credit_Card_Product; the valid set is {CASHBACK, MILES}.
- **Issued_Card**: A Credit_Card_Product that has been approved and opened for a specific Customer_Ref, carrying a card reference, assigned credit limit, and status.
- **Credit_Limit**: The approved spending limit assigned to an Issued_Card, stored as DECIMAL(19,2).
- **Product_Catalogue**: The read-only list of products (deposit account types and Credit_Card_Products) a customer can apply for.
- **Application**: A customer request to open a Deposit_Account of a given type or to be issued a Credit_Card_Product, decided synchronously.
- **Eligibility_Rule**: A deterministic, measurable condition that must hold for an Application to be approved (for example a minimum qualifying balance for a Treasures_Account).
- **Treasures_Eligibility_Threshold**: The minimum total qualifying balance across the customer's existing Deposit_Accounts required to open a Treasures_Account, a configured SGD amount.

## Requirements

### Requirement 1: Browse the product catalogue

**User Story:** As a signed-in customer, I want to see which account types and credit cards I can apply for, so that I can choose a new product to open.

#### Acceptance Criteria

1. WHEN a signed-in customer requests the Product_Catalogue, THE Account_Service SHALL return exactly four catalogue entries, comprising the deposit Account_Type options INVESTMENT and TREASURES and the Credit_Card_Products Cashback_Card and Miles_Card, and SHALL NOT include the SAVINGS or CURRENT Account_Type options.
2. WHEN the Product_Catalogue is returned, THE Account_Service SHALL include for each catalogue entry a non-empty product code, a non-empty display name, and a product category whose value is one of the set {DEPOSIT_ACCOUNT, CREDIT_CARD}.
3. WHERE a catalogue entry is a Credit_Card_Product, THE Account_Service SHALL include a Reward_Type whose value is one of the set {CASHBACK, MILES}.
4. WHERE a catalogue entry is the Treasures_Account, THE Account_Service SHALL include the Treasures_Eligibility_Threshold as a non-negative SGD amount with two decimal places.
5. IF the request carries no Customer_Ref claim, THEN THE Account_Service SHALL reject the request with an authorization error, SHALL NOT return any catalogue data, and SHALL leave all stored data unchanged.

### Requirement 2: Open an Investment account

**User Story:** As a signed-in customer, I want to open an Investment account, so that I can hold a separate investment balance.

#### Acceptance Criteria

1. WHEN a signed-in customer applies to open an Investment_Account, THE Account_Service SHALL create a Deposit_Account with `account-type = INVESTMENT`, currency SGD, balance 0.00, and status ACTIVE, owned by the request's Customer_Ref.
2. WHEN an Investment_Account is created in Account_Service, THE Account_Service SHALL cause a mirrored account row with the same account number, Customer_Ref, currency, and balance to exist in Payment_Service so that internal transfers operate on the new account.
3. IF the mirrored account row cannot be made to exist in Payment_Service, THEN THE Account_Service SHALL decline the Application, SHALL retain no Investment_Account record in Account_Service, and SHALL leave no mirrored row in Payment_Service.
4. THE Account_Service SHALL assign each opened Deposit_Account an account number that is unique across all existing accounts in both Account_Service and Payment_Service and that matches the account-number format used by existing SAVINGS and CURRENT accounts.
5. IF the customer already holds an open Investment_Account, THEN THE Account_Service SHALL decline the Application with a DUPLICATE_PRODUCT reason and SHALL NOT create a second Investment_Account.
6. IF the requested deposit Account_Type is not one of {SAVINGS, CURRENT, INVESTMENT, TREASURES}, THEN THE Account_Service SHALL decline the Application with an UNKNOWN_PRODUCT reason and SHALL NOT create an account.
7. WHEN an Investment_Account is opened, THE Account_Service SHALL return the created account's number, Account_Type, currency, balance, and status.
8. IF the request carries no Customer_Ref claim, THEN THE Account_Service SHALL reject the Application with an authorization error and SHALL NOT create an account.
9. WHEN a signed-in customer submits an Investment_Account Application, THE Account_Service SHALL return the approval-or-decline decision within 5 seconds under nominal load.

### Requirement 3: Open a Treasures account with eligibility

**User Story:** As a high-net-worth customer, I want to open a Treasures account when I qualify, so that I can access the high-net-worth product.

#### Acceptance Criteria

1. WHEN a signed-in customer applies to open a Treasures_Account AND the request carries a Customer_Ref claim AND the customer holds no open Treasures_Account AND the customer's total qualifying balance is greater than or equal to the Treasures_Eligibility_Threshold, THE Account_Service SHALL create a Deposit_Account with `account-type = TREASURES`, currency SGD, balance 0.00, and status ACTIVE, owned by the request's Customer_Ref.
2. THE Account_Service SHALL compute a customer's total qualifying balance as the arithmetic sum of the current balances of all of that customer's Deposit_Accounts whose currency is SGD and whose status is not CLOSED, expressed as a DECIMAL(19,2) SGD amount.
3. WHEN evaluating a Treasures_Account Application, THE Account_Service SHALL apply the decision checks in the following precedence and stop at the first failing check: first the Customer_Ref authorization check, then the duplicate-product check, then the eligibility-threshold check.
4. IF a signed-in customer applies to open a Treasures_Account AND the customer holds no open Treasures_Account AND the customer's total qualifying balance is less than the Treasures_Eligibility_Threshold, THEN THE Account_Service SHALL decline the Application with a NOT_ELIGIBLE reason and SHALL NOT create a Treasures_Account.
5. IF a signed-in customer applies to open a Treasures_Account AND the customer already holds an open Treasures_Account, THEN THE Account_Service SHALL decline the Application with a DUPLICATE_PRODUCT reason and SHALL NOT create a second Treasures_Account.
6. IF a Treasures_Account Application request carries no Customer_Ref claim, THEN THE Account_Service SHALL reject the Application with an authorization error and SHALL NOT create a Treasures_Account.
7. THE Account_Service SHALL assign each opened Treasures_Account a unique account number distinct from every existing account number.
8. WHEN a Treasures_Account is created in Account_Service, THE Account_Service SHALL cause a mirrored account row with the same account number, Customer_Ref, currency, and balance to exist in Payment_Service so that internal transfers operate on the new account.
9. WHEN a Treasures_Account is opened, THE Account_Service SHALL return the created account's number, Account_Type, currency, balance, and status.
10. THE Account_Service SHALL read the Treasures_Eligibility_Threshold from configuration rather than a hard-coded literal in business logic.

### Requirement 4: Apply for a credit card

**User Story:** As a signed-in customer, I want to apply for a Cashback or Miles credit card, so that I can be issued a card product.

#### Acceptance Criteria

1. WHEN a signed-in customer applies for a Credit_Card_Product identified by its product code AND the product code matches Cashback_Card or Miles_Card AND the customer holds no Issued_Card of that Credit_Card_Product, THE Account_Service SHALL approve the Application and issue an Issued_Card.
2. WHEN a credit card Application is approved, THE Account_Service SHALL create an Issued_Card owned by the request's Customer_Ref, carrying a card reference unique across all existing Issued_Cards, the product's Reward_Type, a Credit_Limit equal to the applied Credit_Card_Product's configured default limit stored as DECIMAL(19,2), and status ACTIVE.
3. THE Account_Service SHALL read each Credit_Card_Product's default Credit_Limit from configuration rather than a hard-coded literal in business logic, as an SGD amount in the range 0.01 to 9999999999999999.99.
4. IF the applied product code does not match Cashback_Card or Miles_Card, THEN THE Account_Service SHALL decline the Application with an UNKNOWN_PRODUCT reason and SHALL NOT create an Issued_Card.
5. IF the customer already holds an Issued_Card of the applied Credit_Card_Product, THEN THE Account_Service SHALL decline the Application with a DUPLICATE_PRODUCT reason and SHALL NOT issue a second card of that product.
6. WHEN a credit card Application is approved, THE Account_Service SHALL return the Issued_Card's card reference, product code, Reward_Type, Credit_Limit, and status.
7. IF the request carries no Customer_Ref claim, THEN THE Account_Service SHALL reject the Application with an authorization error and SHALL NOT issue a card.

### Requirement 5: View issued cards

**User Story:** As a signed-in customer, I want to see the credit cards issued to me, so that I can confirm what I hold.

#### Acceptance Criteria

1. WHEN a signed-in customer requests their Issued_Cards, THE Account_Service SHALL return only the Issued_Cards whose owner matches the request's Customer_Ref.
2. WHEN a signed-in customer requests their Issued_Cards AND the request's Customer_Ref owns no Issued_Cards, THE Account_Service SHALL return an empty collection with a success indication rather than an error.
3. WHEN THE Account_Service returns an Issued_Card, THE Account_Service SHALL include the card reference, product code, Reward_Type, Credit_Limit, and status for that Issued_Card.
4. WHEN THE Account_Service returns a card reference, THE Account_Service SHALL return it in masked form such that at most the last 4 characters are shown and all preceding characters are replaced with a fixed masking character.
5. IF a customer requests an Issued_Card that is not owned by the request's Customer_Ref, THEN THE Account_Service SHALL respond identically to the case where no Issued_Card with that reference exists, without any indication of whether a card with that reference exists.
6. IF the request carries no Customer_Ref claim, THEN THE Account_Service SHALL reject the request with an authorization error and SHALL return no Issued_Card data.

### Requirement 6: Ownership is always derived from the token

**User Story:** As the bank, I want product ownership determined only by the authenticated token, so that a customer can never open or view products for another customer.

#### Acceptance Criteria

1. WHEN a Deposit_Account is opened, THE Account_Service SHALL set the account's owner to the Customer_Ref taken from the authenticated token.
2. WHEN an Issued_Card is created, THE Account_Service SHALL set the card's owner to the Customer_Ref taken from the authenticated token.
3. IF an Application request body, query parameter, or path supplies a customer identifier that differs from the token's Customer_Ref, THEN THE Account_Service SHALL ignore the supplied identifier and use the token's Customer_Ref as the owner.
4. WHEN a customer requests a listing of accounts, cards, or the Product_Catalogue, THE Account_Service SHALL return only records owned by the request's Customer_Ref and SHALL exclude every record owned by any other Customer_Ref.
5. IF a request targets a specific Deposit_Account or Issued_Card owned by a Customer_Ref other than the request's Customer_Ref, THEN THE Account_Service SHALL reject the request with an authorization error and SHALL NOT return or modify that record.

### Requirement 7: Preserve existing account and transfer behaviour

**User Story:** As the bank, I want the new products to leave existing behaviour intact, so that current account listing and transfers keep working.

#### Acceptance Criteria

1. WHEN a signed-in customer lists their accounts, THE Account_Service SHALL return each SAVINGS and CURRENT account owned by the request's Customer_Ref with its account number, Account_Type, currency, balance, and status.
2. WHERE the authenticated customer holds no INVESTMENT or TREASURES account and no Issued_Card, THE Account_Service SHALL return an account listing identical to the listing it would have returned before this feature.
3. WHEN a transfer is requested between two SGD Deposit_Accounts both owned by the request's Customer_Ref, THE Payment_Service SHALL process the transfer as a single atomic local transaction regardless of whether each account's Account_Type is SAVINGS, CURRENT, INVESTMENT, or TREASURES.
4. WHEN a transfer involves an INVESTMENT or TREASURES account, THE Payment_Service SHALL apply the same ownership, currency-match, and sufficient-funds checks it applies to SAVINGS and CURRENT accounts.
5. WHEN Account_Service starts up, THE Account_Service SHALL complete schema validation with no schema-mismatch error, with the schema created solely by Flyway migrations.
6. IF a new Flyway migration does not follow the existing `Vn__description.sql` naming sequence, THEN THE Account_Service SHALL fail startup rather than apply an out-of-sequence migration.
7. THE Account_Service SHALL store all monetary values for new products as DECIMAL(19,2).
