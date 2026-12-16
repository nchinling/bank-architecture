# Design Document

## Overview

This feature adds two new deposit account types (`INVESTMENT`, `TREASURES`) and two
credit-card products (Cashback, Miles) to the RP Digital Bank Sandbox, plus the ability
to **browse a catalogue** and **apply/open** a product. All new behaviour is backend-only,
exposed through the existing Gateway, with ownership always derived from the token
(Req 6). This iteration covers catalogue + apply/open + list issued cards; card servicing
(spend, statements, repayment, interest, rewards) is out of scope (Scope Decisions 3).

### Where each piece lives

All new endpoints and persistence live in **account-service** (port 8083):

| Capability | Requirement | Home |
|---|---|---|
| Product catalogue | Req 1 | account-service (new `CatalogueController`) |
| Open deposit account (INVESTMENT / TREASURES) | Req 2, Req 3 | account-service (extend account domain) |
| Apply for credit card | Req 4 | account-service (new card domain) |
| List / get issued cards | Req 5 | account-service (new card domain) |
| Mirrored deposit row for transfers | Req 2.2, 2.3, 3.8 | payment-service (new **internal** account-create endpoint) |
| Transfers over new account types | Req 7.3, 7.4 | payment-service (unchanged — type-agnostic) |

**Why account-service owns credit cards (confirming Scope Decision 2).** Credit cards are a
new domain, but putting them in account-service is the simplest fit for this iteration:

- account-service already terminates the `/accounts` JWT, resolves `customer_ref` via
  `CurrentUser`, owns the `GlobalExceptionHandler` → HTTP mapping, and runs Flyway for its
  own schema. Reusing it means no new service, no new gateway JWT wiring, no new database.
- The Treasures eligibility check (Req 3.2) must read the customer's **deposit balances**,
  which account-service already owns. Co-locating cards avoids a cross-service read just to
  issue a card and keeps the eligibility source authoritative and local.
- Cards share nothing with payment-service's transfer ledger (cards are not transferable in
  this iteration), so there is no pull toward payment-service.

A dedicated `card-service` is the natural future home once card servicing (balances,
statements, rewards) arrives, but standing one up now — new module, new DB, new gateway
route, new JWT config — is unjustified for a catalogue-plus-issue feature. The card tables
are namespaced (`issued_cards`) and accessed through their own repository/service, so
extracting them later is a move, not a rewrite.

### How it fits the existing services

```mermaid
graph LR
    client[External client] -->|/api/v1/** + X-Sandbox-Key + JWT| gw[Gateway :8081]
    gw -->|/api/v1/catalogue/**| acc
    gw -->|/api/v1/accounts/**| acc
    gw -->|/api/v1/cards/**| acc
    gw -->|/api/v1/payments/**| pay
    subgraph acc[account-service :8083]
        cat[CatalogueController]
        actrl[AccountController +open]
        cctrl[CardController]
        asvc[AccountService]
        csvc[CardService]
        pc[PaymentMirrorClient]
        adb[(sandbox_account:\naccounts, issued_cards)]
    end
    subgraph pay[payment-service :8085]
        ictrl[InternalAccountController]
        pdb[(sandbox_payment:\naccounts, ledger, event_outbox)]
    end
    asvc --> adb
    csvc --> adb
    pc -->|POST /internal/accounts| ictrl
    ictrl --> pdb
    acc -. read-only outbox poll .-> pdb
```

The existing read path (`listMyAccounts`, `getMyAccount`), the transfer path, the outbox
balance-sync poller, and the AI assistant are **unchanged** (Req 7, Scope Decision 5). New
deposit types surface automatically because the assistant and listing format by the
`accountType` string.

## Architecture

### Request flow and trust boundaries

Every new endpoint sits behind the same chain as the existing ones (Req 1.5, 6):

1. **Gateway (:8081)** enforces `X-Sandbox-Key`, rate limiting, and edge JWT validation,
   then routes `/api/v1/<resource>/**` to account-service with `StripPrefix=2`.
2. **account-service** re-validates the JWT per-service (`ResourceServerSecurityConfig`,
   `anyRequest().authenticated()`), so a missing/invalid token is a 401 *before* any
   controller runs. The controller then resolves `customer_ref` via
   `CurrentUser.customerReference()`; absence of the claim on an otherwise-valid token is a
   `NO_CUSTOMER_REF` business error → 403 (Req 1.5, 2.8, 3.6, 4.7, 5.6).

Ownership is **always** the token's `customer_ref`; request body/path/query customer
identifiers are ignored (Req 6.1–6.3). "Not yours" is indistinguishable from "not found"
for single-resource reads (Req 5.5), exactly as `getOwnedAccount` already does for accounts.

### The account-open dual-write (the central design decision)

Opening an `INVESTMENT`/`TREASURES` account must create the row in account-service **and**
cause a mirrored row (same account number, customer_ref, currency, balance) to exist in
payment-service so transfers work (Req 2.2, 3.8). Req 2.3 makes the failure mode strict:
if the mirror cannot be made to exist, account-service must **retain no account record and
leave no mirrored row** — an all-or-nothing open.

The two rows live in two databases (`sandbox_account`, `sandbox_payment`), so there is no
single local transaction spanning both. Three options:

**Option A — synchronous REST call to a new payment-service internal endpoint, with a
compensating rollback. (RECOMMENDED)**
account-service persists its account row, then calls `POST /internal/accounts` on
payment-service in the same request. The payment mirror insert is idempotent on
`account_number`. Ordering and failure handling:

1. Reserve a unique account number (Req 2.4, 3.7).
2. In a local transaction, insert the account-service `accounts` row.
3. Call payment-service to create the mirror.
   - **Success** → commit; return the created account (Req 2.7, 3.9).
   - **Failure/timeout** → the mirror does not exist, so **roll back** the account-service
     row (the local transaction has not committed yet) and decline the application with
     `MIRROR_UNAVAILABLE`. No orphan in either service (Req 2.3).

   The mirror call is made *before* the local commit so a failed mirror simply aborts the
   still-open transaction — no compensating delete needed in the common path. A
   compensating delete is only the fallback if the mirror call returns success but the
   local commit then fails (rare): account-service issues `DELETE /internal/accounts/{n}`
   (also idempotent) on the next tick/at commit-failure handling. This keeps Req 2.3's
   invariant: there is never a committed account-service row without a mirror, and never a
   mirror without an account-service row.

- *Pros:* satisfies Req 2.3 **synchronously** — the caller is told success only after the
  mirror exists, matching "SHALL cause a mirrored row to exist" as a pre-return guarantee.
  Decision returned well within 5 s (Req 2.9). Minimal new surface.
- *Cons:* a new internal endpoint on payment-service and a small synchronous coupling at
  open time. This coupling is acceptable: opening is a rare, interactive operation (unlike
  transfers), and the sandbox runs all services together.

**Option B — outbox / event-driven eventual mirror.**
account-service commits its row and stages an `AccountOpened` event; payment-service
consumes it and creates the mirror later. Reuses the existing outbox machinery in spirit.

- *Rejected* because it is **eventually** consistent: between commit and consumption there
  is a committed account-service account with no mirror — a transfer in that window would
  fail "account not found". More importantly it cannot honour Req 2.3's "retain no record"
  on mirror failure: the account row is already committed and visible. Making it strict
  would require a reversal/compensation saga, which is heavier than Option A. The existing
  outbox is also **one-directional** (payment → consumers) and only carries balance
  deltas, never account creation; bending it to create accounts inverts its ownership model.

**Option C — account-service writes the payment `accounts` table directly.**

- *Rejected*: violates the sandbox's per-service-schema invariant (each service owns and
  Flyway-manages its own schema; account-service only ever *reads* `sandbox_payment`, and
  only the outbox, read-only). Cross-writing another service's tables breaks `ddl-auto`
  ownership boundaries and the whole point of per-service databases.

**Decision: Option A.** It is the only option that meets Req 2.3's strict no-orphan
invariant at the moment the open call returns, with the least new machinery.

#### Transaction boundaries (Option A, concretely)

- account-service `OpenAccountService.open(...)` is `@Transactional`. Inside it:
  validate (type, duplicate, eligibility) → `accountRepository.save(account)` →
  `paymentMirrorClient.createMirror(...)`.
- `createMirror` is a synchronous HTTP call. A non-2xx response or transport
  error throws, which rolls back the enclosing transaction (the account-service row is
  never committed). The customer sees a declined application (`MIRROR_UNAVAILABLE` → 502/503
  class, see Error Handling), and both stores are unchanged (Req 2.3).
- payment-service `POST /internal/accounts` is itself `@Transactional` and **idempotent**:
  if a row with that `account_number` already exists with the same owner/currency it
  returns 200 (treated as success), so a retried open cannot create duplicates.
- The payment mirror row is created with `balance = 0.00`, `status = ACTIVE`,
  `currency = SGD`, matching the account-service row (Req 2.1, 2.2, 3.1, 3.8).

### Account-number generation (Req 2.4, 3.7)

Existing numbers follow `ACC-dddd` (`ACC-1001`…`ACC-2002`), stored as `VARCHAR(20)`,
unique in both services. New accounts keep that format. The number is generated in
account-service and must be unique across **both** services' `accounts` tables. Because the
mirror insert is unique-constrained on `account_number` in payment-service too, a collision
surfaces as a mirror failure and aborts the open (no orphan). Generation strategy: a
monotonic candidate derived from a dedicated sequence/`account_number_seq` table or
`ACC-` + zero-padded next value, retried on the (rare) uniqueness clash. The format matches
existing SAVINGS/CURRENT accounts (Req 2.4).

## Components and Interfaces

### account-service (new and changed)

- **`CatalogueController`** (`/catalogue`, new) — `GET /catalogue` returns the four
  catalogue entries (Req 1). Requires `customer_ref` (Req 1.5).
- **`AccountController`** (`/accounts`, extended) — add `POST /accounts` to open a deposit
  account of a given `accountType` (Req 2, 3). Existing GETs unchanged (Req 7.1, 7.2).
- **`CardController`** (`/cards`, new) — `POST /cards` apply (Req 4); `GET /cards` list
  (Req 5.1–5.4); `GET /cards/{cardRef}` get one, owner-scoped with not-found masking
  (Req 5.5).
- **`OpenAccountService`** (new) — orchestrates validation + dual-write (Option A). Holds
  the account-type validation set `{SAVINGS, CURRENT, INVESTMENT, TREASURES}` (Req 2.6),
  duplicate check (Req 2.5, 3.5), Treasures eligibility (Req 3.1–3.4), decision precedence
  (Req 3.3).
- **`CardService`** (new) — product-code validation (Req 4.1, 4.4), duplicate check
  (Req 4.5), issue with configured default limit (Req 4.2, 4.3), owner-scoped queries and
  card-ref masking (Req 5).
- **`CatalogueService`** (new) — builds the catalogue from configuration (Req 1, 9).
- **`PaymentMirrorClient`** (new) — thin `RestClient` wrapper calling payment-service's
  internal endpoint; base URL configurable (`payment.internal.base-url`, defaulting to
  `http://localhost:8085` and env-overridable like the AI client's gateway URL).
- **`AccountService`** (existing) — unchanged read methods; `OpenAccountService` reuses
  `AccountRepository`.
- **`GlobalExceptionHandler`** (extended) — add the new error-code → HTTP mappings.

### payment-service (new)

- **`InternalAccountController`** (`/internal/accounts`, new) — `POST` creates the mirror
  row idempotently; optional `DELETE /{accountNumber}` for the compensating path. These are
  **internal** (service-to-service) endpoints and are **not** exposed through the Gateway
  (no new gateway route for `/internal/**`). They still sit behind the service's JWT /
  network boundary; in the sandbox they are reachable only on the internal network.

### Catalogue entry (interface shape, Req 1.2–1.4)

```
CatalogueEntry {
  productCode   : String  (non-empty)          // e.g. INVESTMENT, TREASURES, CARD_CASHBACK, CARD_MILES
  displayName   : String  (non-empty)
  category      : String  in {DEPOSIT_ACCOUNT, CREDIT_CARD}
  rewardType    : String? in {CASHBACK, MILES}  // present only for CREDIT_CARD
  eligibilityThreshold : BigDecimal?            // present only for TREASURES, DECIMAL(19,2) >= 0
}
```

## Data Models

### Deposit accounts (existing table, no structural change)

The `accounts` table already supports the new types: `account_type` is free-form
`VARCHAR(20)`, so `INVESTMENT`/`TREASURES` need **no DDL change**. The valid set is enforced
in application code, not by the column (Req 2.6). Opening writes `currency='SGD'`,
`balance=0.00`, `status='ACTIVE'` (Req 2.1, 3.1). Money stays `DECIMAL(19,2)` (Req 7.7).

### New table: `issued_cards` (account-service, Flyway `V5`)

Next migration in sequence is `V5` (existing are V1–V4; Req 7.5, 7.6).

```sql
-- V5__create_issued_cards.sql  (account-service, sandbox_account)
CREATE TABLE issued_cards (
    id            BIGINT        NOT NULL AUTO_INCREMENT,
    card_ref      VARCHAR(36)   NOT NULL,
    customer_ref  VARCHAR(36)   NOT NULL,
    product_code  VARCHAR(40)   NOT NULL,   -- CARD_CASHBACK | CARD_MILES
    reward_type   VARCHAR(20)   NOT NULL,   -- CASHBACK | MILES
    credit_limit  DECIMAL(19,2) NOT NULL,   -- Req 7.7, 4.2
    status        VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE',
    created_at    TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uq_issued_cards_ref UNIQUE (card_ref),                     -- Req 4.2
    CONSTRAINT uq_issued_cards_owner_product UNIQUE (customer_ref, product_code), -- Req 4.5
    INDEX idx_issued_cards_customer (customer_ref)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

- `card_ref` is a generated unique reference (e.g. UUID or `CARD-<uuid>`), stored **in
  full**; masking happens only on output (Req 5.4), never at rest.
- The `(customer_ref, product_code)` unique constraint backs the duplicate rule (Req 4.5) as
  a hard database invariant in addition to the application check.
- No structural change for deposit accounts, so account-service still validates its schema
  cleanly on startup (Req 7.5, 7.6).

`JpaEntity`: `IssuedCard` mirrors the `Account` entity style (constructor sets `createdAt`,
getters only, `@Column(precision=19, scale=2)` for `credit_limit`). `CardRepository extends
JpaRepository<IssuedCard, Long>` with `findByCustomerRef`, `findByCardRef`, and
`existsByCustomerRefAndProductCode`.

### Mirror row (payment-service, existing `accounts` table)

No new table. The internal endpoint inserts the same columns the seed uses
(`account_number, customer_ref, currency, balance, status`) with `balance=0.00`,
`status='ACTIVE'`. This is exactly the shape transfers already operate on (Req 7.3, 7.4),
so transfers over INVESTMENT/TREASURES accounts are indistinguishable from SAVINGS/CURRENT.

### Product catalogue & per-product config: configuration, not a table (Req 9)

Per Scope Decision 9 and Req 1, 3.10, 4.3, the catalogue and all tunable values are
**configuration-driven** via `@ConfigurationProperties`, not a database table. Rationale:

- The catalogue is a small, fixed, read-only set (exactly four entries, Req 1.1) that
  changes with product definitions, not customer data. A table would add a migration,
  seeding, and an admin path for zero behavioural benefit in this iteration.
- Req 3.10 and 4.3 require thresholds/limits to come from configuration rather than code
  literals; a typed `@ConfigurationProperties` bean is the idiomatic Spring fit and matches
  the existing `AiProperties` and `sandbox.compliance.aml.*` patterns already in the repo.
- Values are env-overridable with sandbox-style defaults (see Configuration section).

```mermaid
erDiagram
    ACCOUNTS {
        bigint id PK
        varchar account_number UK
        varchar customer_ref
        varchar account_type
        varchar currency
        decimal balance
        varchar status
        bigint version
    }
    ISSUED_CARDS {
        bigint id PK
        varchar card_ref UK
        varchar customer_ref
        varchar product_code
        varchar reward_type
        decimal credit_limit
        varchar status
    }
    PAYMENT_ACCOUNTS {
        bigint id PK
        varchar account_number UK
        varchar customer_ref
        varchar currency
        decimal balance
    }
    ACCOUNTS ||..|| PAYMENT_ACCOUNTS : "mirrored by account_number (dual-write)"
```

## REST API Design

All paths below are the **gateway** paths (`/api/v1/...`). With `StripPrefix=2`, the
controller base path in account-service is the path minus `/api/v1`. Ownership is always
the token's `customer_ref`; no endpoint accepts a customer identifier in body/path/query
(Req 6.3).

### Gateway routes (new, in `gateway/src/main/resources/application.yml`)

Routes are static and match by path prefix, so each **new prefix** needs its own route
block. `catalogue` and `cards` are new prefixes; `accounts` already has a route and the new
`POST /accounts` reuses it (no new route needed for opening).

```yaml
            - id: catalogue-service
              uri: ${ACCOUNT_URI:http://localhost:8083}
              predicates:
                - Path=/api/v1/catalogue/**
              filters:
                - StripPrefix=2
            - id: cards-service
              uri: ${ACCOUNT_URI:http://localhost:8083}
              predicates:
                - Path=/api/v1/cards/**
              filters:
                - StripPrefix=2
```

Resulting controller base paths in account-service: `/catalogue`, `/accounts`, `/cards`.
No gateway route is added for `/internal/**` — the payment-service mirror endpoint is
service-to-service only and must not be reachable from the edge.

### Endpoint summary

| Method | Gateway path | Controller path | Purpose | Success | Req |
|---|---|---|---|---|---|
| GET  | `/api/v1/catalogue` | `/catalogue` | Browse catalogue | 200 | 1 |
| POST | `/api/v1/accounts` | `/accounts` | Open deposit account | 201 | 2, 3 |
| GET  | `/api/v1/accounts` | `/accounts` | List accounts (existing) | 200 | 7.1, 7.2 |
| GET  | `/api/v1/accounts/{n}` | `/accounts/{n}` | Get account (existing) | 200 | 7.1 |
| POST | `/api/v1/cards` | `/cards` | Apply for card | 201 | 4 |
| GET  | `/api/v1/cards` | `/cards` | List issued cards | 200 | 5.1, 5.2 |
| GET  | `/api/v1/cards/{cardRef}` | `/cards/{cardRef}` | Get one issued card | 200 | 5.3–5.5 |

### DTOs (records with `from()` factories, matching `AccountResponse`)

```
// Catalogue
record CatalogueResponse(String productCode, String displayName, String category,
                         String rewardType, BigDecimal eligibilityThreshold)   // from(CatalogueEntry)

// Open deposit account
record OpenAccountRequest(String accountType)                                  // body: ONLY the type
record AccountResponse(String accountNumber, String accountType, String currency,
                       BigDecimal balance, String status)                      // existing, reused (Req 2.7, 3.9)

// Apply for card
record ApplyCardRequest(String productCode)                                    // body: ONLY the product code
record CardResponse(String cardRef, String productCode, String rewardType,
                    BigDecimal creditLimit, String status)                     // from(IssuedCard): masks cardRef (Req 5.4)
```

- `OpenAccountRequest`/`ApplyCardRequest` deliberately carry **no** customer field; if a
  client sends one it is ignored (Req 6.3).
- `CardResponse.from(IssuedCard)` applies masking: keep at most the last 4 characters,
  replace all preceding with a fixed mask character (e.g. `*`), so
  `CARD-1a2b3c4d...wxyz` → `************wxyz` (Req 5.4). Masking is in the factory so every
  code path that returns a card is masked uniformly.

### Error codes and HTTP mapping (account-service `GlobalExceptionHandler`)

The existing handler maps `ACCOUNT_NOT_FOUND`→404, `NO_CUSTOMER_REF`→403, default→400. New
codes are added to the `switch`:

| Error code | HTTP | When | Req |
|---|---|---|---|
| `NO_CUSTOMER_REF` | 403 | token has no `customer_ref` claim | 1.5, 2.8, 3.6, 4.7, 5.6 |
| `UNKNOWN_PRODUCT` | 400 | account type ∉ valid set, or card product code unknown | 2.6, 4.4 |
| `DUPLICATE_PRODUCT` | 409 | already holds this account type / card product | 2.5, 3.5, 4.5 |
| `NOT_ELIGIBLE` | 422 | Treasures qualifying balance below threshold | 3.4 |
| `ACCOUNT_NOT_FOUND` / `CARD_NOT_FOUND` | 404 | resource not owned by caller or absent | 5.5, 6.5 |
| `MIRROR_UNAVAILABLE` | 502 | payment-service mirror write failed (open rolled back) | 2.3 |

Mapping rationale: `DUPLICATE_PRODUCT` is a conflict with current state (409);
`NOT_ELIGIBLE` is a well-formed but unprocessable request (422, consistent with
payment-service's AML `422`); `UNKNOWN_PRODUCT` is a bad request (400);
`MIRROR_UNAVAILABLE` is an upstream dependency failure (502). All responses use the shared
`ApiError` body.

### Decision precedence for Treasures (Req 3.3)

`OpenAccountService` evaluates, stopping at the first failure:
1. `customer_ref` present → else `NO_CUSTOMER_REF` (403).
2. account type valid → else `UNKNOWN_PRODUCT` (400).
3. no existing open account of that type → else `DUPLICATE_PRODUCT` (409).
4. (Treasures only) qualifying balance ≥ threshold → else `NOT_ELIGIBLE` (422).
Then: generate number → persist → mirror (dual-write) → return (Req 3.1, 3.8, 3.9).

Qualifying balance = arithmetic sum of the customer's deposit accounts with `currency='SGD'`
and `status != 'CLOSED'`, as `DECIMAL(19,2)` (Req 3.2), read from account-service's own
`accounts` table (the authoritative balance source).

## Configuration

A typed `@ConfigurationProperties(prefix = "products")` bean holds all tunable product
values; nothing monetary is hard-coded in business logic (Req 3.10, 4.3, 9). Defaults are
sandbox demo values, each env-overridable in the style of the existing `application.yml`
placeholders.

```yaml
# account-service/src/main/resources/application.yml (new block)
products:
  treasures:
    eligibility-threshold: ${TREASURES_ELIGIBILITY_THRESHOLD:100000.00}  # SGD, DECIMAL(19,2) (Req 3.10, 1.4)
  cards:
    cashback:
      product-code: CARD_CASHBACK
      display-name: "Cashback Credit Card"
      reward-type: CASHBACK
      default-credit-limit: ${CASHBACK_DEFAULT_LIMIT:5000.00}            # Req 4.3 (0.01..9999999999999999.99)
    miles:
      product-code: CARD_MILES
      display-name: "Miles Credit Card"
      reward-type: MILES
      default-credit-limit: ${MILES_DEFAULT_LIMIT:8000.00}
  deposit:
    investment:
      product-code: INVESTMENT
      display-name: "Investment Account"
    treasures:
      product-code: TREASURES
      display-name: "Treasures Account"

payment:
  internal:
    base-url: ${PAYMENT_INTERNAL_URL:http://localhost:8085}              # PaymentMirrorClient target
```

- `ProductProperties` exposes the four catalogue entries to `CatalogueService` (Req 1.1),
  the Treasures threshold to `OpenAccountService` (Req 3.10), and each card's default limit
  and reward type to `CardService` (Req 4.2, 4.3).
- The catalogue is derived from config so Req 1.1 (exactly the four entries, excluding
  SAVINGS/CURRENT) holds by construction.
- The threshold default is a non-negative `DECIMAL(19,2)` SGD amount (Req 1.4); card limits
  default within Req 4.3's range.

## Correctness Properties

*A property is a characteristic or behavior that should hold true across all valid
executions of a system — essentially, a formal statement about what the system should do.
Properties serve as the bridge between human-readable specifications and machine-verifiable
correctness guarantees.*

These properties target account-service's pure business logic (catalogue construction,
validation sets, eligibility arithmetic, ownership scoping, masking) and the dual-write
orchestration (with a stubbed mirror client). They are implemented with jqwik (see Testing
Strategy), each at ≥100 iterations. The derivation follows the prework analysis above;
redundant criteria were folded as noted.

### Property 1: Catalogue is exactly the four new products

*For any* configured product set, the catalogue returned by `CatalogueService` contains
exactly four entries whose product codes are {INVESTMENT, TREASURES, CARD_CASHBACK,
CARD_MILES} and contains no entry for SAVINGS or CURRENT.

**Validates: Requirements 1.1**

### Property 2: Every catalogue entry is well-formed

*For any* configured product set, every catalogue entry has a non-empty product code, a
non-empty display name, and a category in {DEPOSIT_ACCOUNT, CREDIT_CARD}; and every entry
whose category is CREDIT_CARD has a reward type in {CASHBACK, MILES}.

**Validates: Requirements 1.2, 1.3**

### Property 3: New resources are owned by the token, never the request body

*For any* open-account or apply-card request, with *any* customer identifier supplied in the
request body, the created deposit account or issued card is owned by the token's
`customer_ref` (and the deposit account is created with currency SGD, balance 0.00, status
ACTIVE; the issued card with status ACTIVE).

**Validates: Requirements 2.1, 4.2, 6.1, 6.2, 6.3**

### Property 4: Dual-write is atomic — no orphan on mirror failure

*For any* deposit-account open, if the payment-service mirror creation succeeds then a
mirror row exists with the same account number, customer_ref, currency, and balance as the
account-service row; and if the mirror creation fails then the open is declined and **no**
account-service row and **no** mirror row is retained.

**Validates: Requirements 2.2, 2.3, 3.8**

### Property 5: Assigned account numbers are unique and well-formed

*For any* sequence of successful deposit-account opens, every assigned account number is
distinct from every other assigned number and from every pre-existing account number in both
services, and matches the account-number format used by existing SAVINGS and CURRENT
accounts.

**Validates: Requirements 2.4, 3.7**

### Property 6: Holding a product blocks a second of the same product

*For any* customer and *any* product (a deposit account type or a credit-card product) the
customer already holds open, a second application for that same product is declined with
DUPLICATE_PRODUCT and the count of that product held by the customer remains one.

**Validates: Requirements 2.5, 3.5, 4.5**

### Property 7: Unknown deposit account types are rejected

*For any* requested deposit account type that is not in {SAVINGS, CURRENT, INVESTMENT,
TREASURES}, the open is declined with UNKNOWN_PRODUCT and no account is created.

**Validates: Requirements 2.6**

### Property 8: Unknown card products are rejected

*For any* applied card product code that is not Cashback_Card or Miles_Card, the application
is declined with UNKNOWN_PRODUCT and no card is issued.

**Validates: Requirements 4.4**

### Property 9: Qualifying balance is the SGD, non-closed deposit sum

*For any* set of a customer's deposit accounts, the computed total qualifying balance equals
the arithmetic sum, as DECIMAL(19,2), of exactly those accounts whose currency is SGD and
whose status is not CLOSED.

**Validates: Requirements 3.2**

### Property 10: Treasures approval tracks the eligibility threshold boundary

*For any* Treasures application that passes the authorization and duplicate checks, the
application is approved if and only if the customer's total qualifying balance is greater
than or equal to the configured Treasures_Eligibility_Threshold; when below the threshold it
is declined with NOT_ELIGIBLE and no Treasures account is created.

**Validates: Requirements 3.1, 3.4, 3.10**

### Property 11: Decision checks obey precedence

*For any* application failing one or more decision checks, the reported outcome is that of
the first failing check in the order: authorization (NO_CUSTOMER_REF), then unknown-product,
then duplicate-product, then (for Treasures) eligibility.

**Validates: Requirements 3.3**

### Property 12: Card references are masked on output

*For any* card reference, the value returned by `CardResponse.from` has the same length as
the original, its last `min(4, length)` characters equal the original's last `min(4,
length)` characters, and every preceding character equals the fixed masking character.

**Validates: Requirements 5.4**

### Property 13: Card listing is scoped to the owner

*For any* population of issued cards across multiple customers, the card listing for a given
`customer_ref` returns exactly the cards owned by that `customer_ref` and excludes every card
owned by any other customer.

**Validates: Requirements 5.1, 6.4**

### Property 14: Not-owned and non-existent cards are indistinguishable

*For any* card reference that is not owned by the requesting `customer_ref` — whether it is
owned by another customer or does not exist at all — the single-card request yields an
identical CARD_NOT_FOUND response carrying no card data and no indication of existence.

**Validates: Requirements 5.5, 6.5**

### Property 15: Card responses are complete

*For any* issued card, the `CardResponse` returned for it includes a (masked) card reference,
the product code, the reward type, the credit limit, and the status, all populated.

**Validates: Requirements 5.3**

### Property 16: Existing listing is preserved when no new products are held

*For any* customer holding only SAVINGS and/or CURRENT accounts and no INVESTMENT/TREASURES
account and no issued card, the account listing returned equals the listing the pre-feature
code would have returned (same records and fields).

**Validates: Requirements 7.2**

### Property 17: Transfers are account-type-agnostic

*For any* pair of distinct SGD deposit accounts owned by the caller, the transfer outcome
(ownership, currency-match, and sufficient-funds checks, and the resulting atomic balance
movement) is independent of whether each account's type is SAVINGS, CURRENT, INVESTMENT, or
TREASURES.

**Validates: Requirements 7.3, 7.4**

## Error Handling

All errors use the shared `ApiError` body and `BusinessException(errorCode, message)`,
mapped to HTTP by each service's `GlobalExceptionHandler` (extended, not replaced).

| Scenario | Error code | HTTP | Req |
|---|---|---|---|
| Missing `customer_ref` claim | `NO_CUSTOMER_REF` | 403 | 1.5, 2.8, 3.6, 4.7, 5.6, 6.5 |
| Unknown deposit type / card product | `UNKNOWN_PRODUCT` | 400 | 2.6, 4.4 |
| Duplicate product for customer | `DUPLICATE_PRODUCT` | 409 | 2.5, 3.5, 4.5 |
| Treasures below threshold | `NOT_ELIGIBLE` | 422 | 3.4 |
| Account/card not owned or absent | `ACCOUNT_NOT_FOUND` / `CARD_NOT_FOUND` | 404 | 5.5, 6.5 |
| Payment mirror write failed (open rolled back) | `MIRROR_UNAVAILABLE` | 502 | 2.3 |
| Malformed request body | `VALIDATION_FAILED` | 400 | — |

- **Dual-write failure (Req 2.3):** a mirror call failure throws inside the `@Transactional`
  open, rolling back the account-service row; the client receives `MIRROR_UNAVAILABLE` and
  both stores are unchanged. The compensating `DELETE /internal/accounts/{n}` is only used
  in the rare "mirror succeeded, local commit failed" path and is idempotent.
- **Existence non-leak (Req 5.5, 6.5):** not-owned and non-existent single-resource reads
  both return the same 404 code and body, exactly as `getOwnedAccount` already behaves.
- **Precedence (Req 3.3):** the service evaluates checks in the fixed order and throws at
  the first failure, so the returned code is deterministic for multi-failure inputs.
- **Authentication vs authorization:** a missing/invalid **token** is a 401 from the
  security filter (before controllers); a valid token lacking the **claim** is 403
  `NO_CUSTOMER_REF`, matching the existing services.

## Security

- **Edge (Gateway):** `X-Sandbox-Key` header check, per-key rate limit, and edge JWT
  validation, unchanged. New prefixes (`/catalogue`, `/cards`) are routed with the same
  filters; the open-account `POST` reuses the existing `/accounts` route.
- **Per-service re-validation:** account-service and payment-service each re-validate the
  JWT via `ResourceServerSecurityConfig` (`anyRequest().authenticated()`), so no endpoint
  trusts the gateway alone (defence in depth). Swagger/health remain public by the existing
  matchers.
- **Ownership from token only (Req 6):** every write and read derives the owner from
  `CurrentUser.customerReference()`; request-supplied customer identifiers are ignored
  (Property 3). Listings and single-resource reads are owner-scoped (Properties 13, 14).
- **Internal endpoints:** payment-service `/internal/accounts` is **not** exposed via the
  Gateway and is intended for service-to-service calls on the internal network only. It is
  still behind the service's security filter chain.
- **Card data at rest vs on the wire:** `card_ref` is stored in full and only masked at the
  response boundary (Req 5.4), so lookups by reference still work while responses never leak
  the full reference.

## Testing Strategy

The repo's dual approach is followed: example/integration tests for concrete flows and
wiring, jqwik property tests for universal properties. PBT **applies** here because the core
logic is pure and input-varying (validation sets, eligibility arithmetic, masking, catalogue
construction, ownership scoping) — distinct from IaC/UI/CRUD cases where PBT would not add
value.

### Property-based tests (jqwik)

- **Library:** jqwik on the JUnit 5 platform, pinned to the same **1.9.3** version and
  Surefire configuration already used by ai-assistant-service (includes `**/*Properties.java`
  and runs both engines). account-service's `pom.xml` must add the `jqwik` test dependency,
  the `jqwik.version` property, and the Surefire `<includes>` block (copied from
  ai-assistant-service), since account-service does not currently depend on jqwik.
- **Minimum 100 iterations** per property (`@Property(tries = 100)` or higher, e.g. 200 as
  in `CategorizationConservationProperties`).
- **Tagging:** each property test is annotated
  `@Tag("Feature: new-bank-products, Property {n}")` and documents the property text in its
  Javadoc, matching the existing convention.
- **Pure-logic focus with stubs:** the dual-write atomicity property (Property 4) uses a
  stubbed `PaymentMirrorClient` (success and throwing variants) so the no-orphan invariant is
  tested against account-service's repository without a live payment-service, exactly how
  the AI properties stub the `LlmClient`. The real HTTP wiring is covered by an integration
  test instead (Decision Guide: external I/O → integration, pure logic → property).

Mapping of properties to tests:

| Property | Test type | Notes |
|---|---|---|
| 1, 2 | Property | `CatalogueService` over generated product config |
| 3 | Property | owner-from-token with arbitrary body customer ids |
| 4 | Property + Integration | stubbed mirror client (property); real HTTP (integration) |
| 5 | Property | many opens, assert uniqueness + format |
| 6, 7, 8 | Property | duplicate / unknown over generated inputs |
| 9, 10, 11 | Property | eligibility arithmetic, boundary, precedence |
| 12, 15 | Property | `CardResponse.from` masking/completeness (pure) |
| 13, 14 | Property | card ownership scope / not-found masking |
| 16 | Property | baseline listing preserved (SAVINGS/CURRENT only) |
| 17 | Property | transfer type-agnostic (payment-service, type combos) |

### Example and integration tests

Following the existing `*IntegrationTest` style (`@SpringBootTest` + `@AutoConfigureMockMvc`
+ H2 MySQL mode + mocked `JwtDecoder` + `jwt().jwt(... claim("customer_ref", ref))`):

- **account-service:**
  - `CatalogueIntegrationTest` — GET catalogue returns four entries; 403 without claim
    (Req 1.1, 1.5).
  - `OpenAccountIntegrationTest` — open INVESTMENT/TREASURES returns 201 with fields
    (Req 2.1, 2.7, 3.1, 3.9); duplicate → 409; unknown type → 400; no claim → 403; Treasures
    below threshold → 422. Uses a stubbed/mock `PaymentMirrorClient` bean (success) for the
    happy path and a throwing one to assert 502 + no persisted row (Req 2.3).
  - `CardIntegrationTest` — apply → 201 with masked ref; duplicate → 409; unknown code →
    400; list returns only the caller's cards; get not-owned → 404 identical to absent
    (Req 4, 5).
  - `AccountServiceApplicationTests` (existing) continues to assert context load with
    `ddl-auto=validate` and Flyway-only schema after V5 (Req 7.5, 7.6).
  - The existing `AccountOwnershipIntegrationTest` must keep passing unchanged (Req 7.1,
    7.2).
- **payment-service:**
  - `InternalAccountIntegrationTest` — `POST /internal/accounts` creates a mirror; repeat
    is idempotent; `DELETE` removes it. Not routed through the gateway.
  - `PaymentTransferIntegrationTest` (existing) continues to pass; a new case transfers
    between an INVESTMENT and a CURRENT account to confirm type-agnostic behaviour (Req 7.3,
    7.4).
- **gateway:** a lightweight route test (in the style of the existing gateway tests)
  asserting `/api/v1/catalogue/**` and `/api/v1/cards/**` route to account-service with the
  prefix stripped.

### Treasures eligibility balance source (note)

Qualifying balance (Req 3.2) is computed from **account-service's own `accounts` table** —
the authoritative deposit-balance store for the owning customer — summing SGD, non-CLOSED
balances as `DECIMAL(19,2)`. account-service does not read payment-service balances for this
decision (it only reads payment's outbox, read-only, for the unrelated balance-sync poller),
keeping the eligibility decision local and consistent with the data it owns.

### Schema and migration safety (Req 7.5, 7.6)

- The only new migration is `V5__create_issued_cards.sql`, continuing the `Vn__description`
  sequence; deposit accounts need no DDL change, so `ddl-auto=validate` still passes.
- Flyway enforces the naming/sequence contract: an out-of-sequence migration fails startup
  (Req 7.6). Tests run on H2 in MySQL mode with the same Flyway migrations, matching the
  existing account-service test setup; the `issued_cards` DDL uses portable types already
  proven to validate identically on H2 and MySQL 8.

---

### Open questions / confirmations

- The design assumes Option A (synchronous mirror with rollback) as the dual-write
  mechanism. If eventual consistency were acceptable, Req 2.3's "retain no record" invariant
  would need to be relaxed; that is a requirements change, so Option A is kept.
- Account-number generation uses the existing `ACC-dddd` shape; if a different format is
  desired for new types, Req 2.4 ("matches the format used by existing accounts") would need
  revisiting.
