# Implementation Plan: new-bank-products

## Overview

This plan implements the new deposit account types (`INVESTMENT`, `TREASURES`), the two
credit-card products (Cashback, Miles), the product catalogue, and the apply/open flows,
all backend-only and behind the existing gateway. The design is already in Java/Spring Boot
(no pseudocode), so all tasks use Java matching the existing account-service and
payment-service conventions.

Tasks are ordered so each builds on the previous: first the test harness and config, then
persistence (migration, entity, repository), then the payment-service internal mirror
endpoint, then the account-service mirror client, then the open-account dual-write and card
domain, then the controllers/DTOs/error mappings, then gateway routing, and finally the
property and integration tests that validate the whole. Property tests are placed as
optional sub-tasks next to the code they validate so correctness bugs surface early.

Conventions followed from the design and existing code:
- jqwik 1.9.3 on the JUnit 5 platform, copied from ai-assistant-service (property classes
  named `*Properties.java`, each `@Tag("Feature: new-bank-products, Property n")`, `@Property(tries >= 100)`).
- Integration tests use `@SpringBootTest` + `@AutoConfigureMockMvc` + mocked `JwtDecoder` +
  `jwt().jwt(j -> j.claim("customer_ref", ref))`, H2 in MySQL mode, Flyway-only schema.
- Monetary values are `DECIMAL(19,2)` / `BigDecimal`; ownership always from the token's
  `customer_ref` (`CurrentUser.customerReference()`); DTOs are records with `from()` factories.
- All tunable product values live in `@ConfigurationProperties(prefix="products")` + `application.yml`.

## Tasks

- [x] 1. Set up the property-testing harness in account-service
  - [x] 1.1 Add jqwik test dependency and Surefire config to account-service `pom.xml`
    - Add the `<jqwik.version>1.9.3</jqwik.version>` property and the `net.jqwik:jqwik` test-scoped dependency, copied from `ai-assistant-service/pom.xml`.
    - Add the `maven-surefire-plugin` `<includes>` block (`**/*Test.java`, `**/*Tests.java`, `**/*Properties.java`) so both the Jupiter and jqwik engines run.
    - Rationale: account-service has no jqwik today; the 17 correctness properties cannot run without this.
    - _Requirements: 7.5 (keep existing build/tests green); enables all Properties 1-17_

- [x] 2. Product configuration (ProductProperties + application.yml)
  - [x] 2.1 Create `ProductProperties` `@ConfigurationProperties(prefix = "products")` bean
    - Typed bean in `sg.edu.rp.sandbox.account.config` mirroring the `AiProperties` style: nested `treasures.eligibility-threshold` (BigDecimal), `cards.cashback` / `cards.miles` (product-code, display-name, reward-type, default-credit-limit), and `deposit.investment` / `deposit.treasures` (product-code, display-name).
    - Register binding via `@EnableConfigurationProperties` (or `@ConfigurationPropertiesScan`) on the application class.
    - _Requirements: 1.1, 1.2, 1.3, 1.4, 3.10, 4.2, 4.3; Scope Decision 9_
  - [x] 2.2 Add the `products:` and `payment.internal.base-url` blocks to account-service `application.yml`
    - Add the `products.treasures.eligibility-threshold`, `products.cards.*`, `products.deposit.*` keys and `payment.internal.base-url` (default `http://localhost:8085`, env-overridable `PAYMENT_INTERNAL_URL`), exactly as specified in the design's Configuration section.
    - _Requirements: 3.10, 4.3, 1.4, 2.2_
  - [ ]* 2.3 Write a `ProductProperties` binding test
    - Example test asserting the YAML binds to the bean (threshold, both card limits/reward types, catalogue metadata) and that env-override placeholders resolve.
    - _Requirements: 3.10, 4.3, 1.4_

- [x] 3. `issued_cards` persistence (migration, entity, repository)
  - [x] 3.1 Create Flyway migration `V5__create_issued_cards.sql` in account-service
    - Create `issued_cards` with `card_ref VARCHAR(36)` unique, `(customer_ref, product_code)` unique, `idx_issued_cards_customer` index, `credit_limit DECIMAL(19,2)`, `status` default `ACTIVE`, `created_at` default `CURRENT_TIMESTAMP`, InnoDB/utf8mb4 — exactly the DDL in the design's Data Models section. Must be the next migration in the `Vn__description` sequence (existing are V1-V4).
    - _Requirements: 4.2, 4.5, 7.5, 7.6, 7.7_
  - [x] 3.2 Create the `IssuedCard` JPA entity
    - In `sg.edu.rp.sandbox.account.domain`, mirror the `Account` entity style: protected no-arg ctor for JPA, a public ctor that sets `createdAt`, getters only, `@Column(precision = 19, scale = 2)` for `creditLimit`, columns mapping to the V5 table.
    - _Requirements: 4.2, 7.7_
  - [x] 3.3 Create the `CardRepository`
    - `extends JpaRepository<IssuedCard, Long>` with `findByCustomerRef`, `findByCardRef`, and `existsByCustomerRefAndProductCode`.
    - _Requirements: 4.5, 5.1_

- [x] 4. payment-service internal mirror endpoint (dual-write target)
  - [x] 4.1 Add idempotent mirror create/delete to payment-service account domain + service
    - Add `AccountRepository.existsByAccountNumber` (or reuse `findByAccountNumber`); add a `@Transactional` service method that inserts an `accounts` row (`balance=0.00`, `status=ACTIVE`, `currency=SGD`) idempotently on `account_number` (existing matching row → treat as success), and a delete-by-account-number method for the compensating path.
    - Note: the payment `Account` entity currently has no public constructor for inserts — add a package/public constructor or a factory so the mirror row can be created without breaking existing transfer behaviour.
    - _Requirements: 2.2, 2.3, 3.8_
  - [x] 4.2 Create `InternalAccountController` (`/internal/accounts`) in payment-service
    - `POST /internal/accounts` (idempotent create, returns 200/201) and `DELETE /internal/accounts/{accountNumber}` (idempotent). Add a request DTO carrying `accountNumber`, `customerRef`, `currency`, `balance`. This is service-to-service only and must NOT be added to any gateway route.
    - _Requirements: 2.2, 2.3, 3.8_
  - [ ]* 4.3 Write `InternalAccountIntegrationTest` (payment-service)
    - `POST` creates a mirror row; a repeat `POST` with the same account number is idempotent (no duplicate, success); `DELETE` removes it. Follows the existing `*IntegrationTest` style.
    - _Requirements: 2.2, 2.3, 3.8_

- [x] 5. account-service `PaymentMirrorClient`
  - [x] 5.1 Create `PaymentMirrorClient` (RestClient wrapper)
    - Thin `RestClient` in `sg.edu.rp.sandbox.account` that calls `POST /internal/accounts` and `DELETE /internal/accounts/{n}` on payment-service; base URL from `payment.internal.base-url`. A non-2xx/transport error throws (so it can roll back the enclosing open transaction). Expose a small interface so it can be stubbed in property tests.
    - _Requirements: 2.2, 2.3, 3.8_

- [x] 6. Checkpoint - persistence and wiring foundation
  - Ensure the project compiles and all existing tests pass with the new `pom.xml`, migration, config, and endpoints in place. Ask the user if questions arise.

- [x] 7. Catalogue domain (service, controller, DTO)
  - [x] 7.1 Create `CatalogueService` and the `CatalogueEntry`/`CatalogueResponse` shape
    - `CatalogueService` builds exactly four entries from `ProductProperties` (INVESTMENT, TREASURES, CARD_CASHBACK, CARD_MILES), excluding SAVINGS/CURRENT; set `category` (DEPOSIT_ACCOUNT/CREDIT_CARD), `rewardType` for cards, `eligibilityThreshold` for TREASURES. Add `CatalogueResponse` record with a `from(CatalogueEntry)` factory.
    - _Requirements: 1.1, 1.2, 1.3, 1.4_
  - [x] 7.2 Create `CatalogueController` (`GET /catalogue`)
    - Requires `customer_ref` via `CurrentUser` → else `NO_CUSTOMER_REF`; returns the four `CatalogueResponse` entries.
    - _Requirements: 1.1, 1.5, 6.4_
  - [ ]* 7.3 Property tests for catalogue construction
    - **Property 1: Catalogue is exactly the four new products** — _Validates: Requirements 1.1_
    - **Property 2: Every catalogue entry is well-formed** — _Validates: Requirements 1.2, 1.3_
    - jqwik over generated product config; `@Tag("Feature: new-bank-products, Property 1")` / `Property 2`, `tries >= 100`.

- [x] 8. Open-account domain (OpenAccountService + dual-write)
  - [x] 8.1 Implement account-number generation in `ACC-dddd` format, unique across both services
    - Generate a candidate in the existing `ACC-dddd` shape (sequence/`account_number_seq` or next-value with zero padding); uniqueness is further guaranteed because the payment mirror insert is unique-constrained on `account_number` (a clash surfaces as a mirror failure and aborts the open).
    - _Requirements: 2.4, 3.7_
  - [x] 8.2 Implement `OpenAccountService.open(...)` with validation, eligibility, and Option A dual-write
    - `@Transactional`: validation set `{SAVINGS, CURRENT, INVESTMENT, TREASURES}`; duplicate check (one open account per new deposit type); Treasures eligibility = sum of the customer's deposit accounts with `currency='SGD'` and `status != 'CLOSED'` as `DECIMAL(19,2)` ≥ configured threshold; decision precedence (NO_CUSTOMER_REF → UNKNOWN_PRODUCT → DUPLICATE_PRODUCT → NOT_ELIGIBLE). Then generate number → `accountRepository.save` → `paymentMirrorClient.createMirror(...)` before commit; mirror failure throws → rollback (no orphan). Handle the rare "mirror ok, commit failed" path with the idempotent compensating `DELETE`.
    - New accounts open with `currency=SGD`, `balance=0.00`, `status=ACTIVE`, owner = token `customer_ref`.
    - _Requirements: 2.1, 2.2, 2.3, 2.5, 2.6, 3.1, 3.2, 3.3, 3.4, 3.5, 3.8, 6.1, 6.3_
  - [ ]* 8.3 Property tests for open-account logic (stubbed mirror client)
    - **Property 3: New resources are owned by the token, never the request body** — _Validates: Requirements 2.1, 4.2, 6.1, 6.2, 6.3_
    - **Property 4: Dual-write is atomic - no orphan on mirror failure** (stubbed success/throwing `PaymentMirrorClient`) — _Validates: Requirements 2.2, 2.3, 3.8_
    - **Property 5: Assigned account numbers are unique and well-formed** — _Validates: Requirements 2.4, 3.7_
    - **Property 6: Holding a product blocks a second of the same product** (deposit side) — _Validates: Requirements 2.5, 3.5, 4.5_
    - **Property 7: Unknown deposit account types are rejected** — _Validates: Requirements 2.6_
    - **Property 9: Qualifying balance is the SGD, non-closed deposit sum** — _Validates: Requirements 3.2_
    - **Property 10: Treasures approval tracks the eligibility threshold boundary** — _Validates: Requirements 3.1, 3.4, 3.10_
    - **Property 11: Decision checks obey precedence** — _Validates: Requirements 3.3_
    - Each property in its own `*Properties.java`, tagged `Feature: new-bank-products, Property n`, `tries >= 100`.

- [x] 9. Extend `AccountController` with `POST /accounts`
  - [x] 9.1 Add `OpenAccountRequest` record and the `POST /accounts` handler
    - `OpenAccountRequest(String accountType)` carrying ONLY the type (any supplied customer id is ignored); handler resolves owner from `CurrentUser`, calls `OpenAccountService.open`, returns `AccountResponse` with 201. Existing GET handlers unchanged.
    - _Requirements: 2.1, 2.7, 3.1, 3.9, 6.1, 6.3, 7.1, 7.2_

- [x] 10. Card domain (service, controller, DTOs, masking)
  - [x] 10.1 Implement `CardService`
    - Product-code validation against configured Cashback/Miles codes (else UNKNOWN_PRODUCT); duplicate check via `existsByCustomerRefAndProductCode` (else DUPLICATE_PRODUCT); issue with configured default credit limit, reward type, `status=ACTIVE`, unique `card_ref`, owner = token `customer_ref`. Owner-scoped list (`findByCustomerRef`) and single-get with not-found masking (`findByCardRef` filtered by owner → `CARD_NOT_FOUND` when not owned or absent).
    - _Requirements: 4.1, 4.2, 4.3, 4.4, 4.5, 5.1, 5.2, 5.3, 5.5, 6.2, 6.3, 6.5_
  - [x] 10.2 Add `ApplyCardRequest` and `CardResponse` records with masking in `from()`
    - `ApplyCardRequest(String productCode)` (type only); `CardResponse.from(IssuedCard)` masks `cardRef` (keep last `min(4,len)` chars, replace preceding with a fixed mask char) and includes product code, reward type, credit limit, status.
    - _Requirements: 5.3, 5.4_
  - [x] 10.3 Create `CardController` (`POST /cards`, `GET /cards`, `GET /cards/{cardRef}`)
    - `POST` apply (201); `GET /cards` list owner's cards (200, empty collection when none); `GET /cards/{cardRef}` owner-scoped with not-found masking. All require `customer_ref`.
    - _Requirements: 4.1, 4.6, 4.7, 5.1, 5.2, 5.3, 5.4, 5.5, 5.6, 6.4_
  - [ ]* 10.4 Property tests for card logic
    - **Property 6: Holding a product blocks a second of the same product** (card side; may be combined with 8.3) — _Validates: Requirements 4.5_
    - **Property 8: Unknown card products are rejected** — _Validates: Requirements 4.4_
    - **Property 12: Card references are masked on output** — _Validates: Requirements 5.4_
    - **Property 13: Card listing is scoped to the owner** — _Validates: Requirements 5.1, 6.4_
    - **Property 14: Not-owned and non-existent cards are indistinguishable** — _Validates: Requirements 5.5, 6.5_
    - **Property 15: Card responses are complete** — _Validates: Requirements 5.3_
    - Each property in its own `*Properties.java`, tagged accordingly, `tries >= 100`.

- [x] 11. Extend account-service `GlobalExceptionHandler`
  - [x] 11.1 Add the new error-code → HTTP mappings
    - Add to the `switch`: `UNKNOWN_PRODUCT`→400, `DUPLICATE_PRODUCT`→409, `NOT_ELIGIBLE`→422, `CARD_NOT_FOUND`→404, `MIRROR_UNAVAILABLE`→502 (keep existing `ACCOUNT_NOT_FOUND`→404, `NO_CUSTOMER_REF`→403, default→400).
    - _Requirements: 2.3, 2.5, 2.6, 3.4, 3.5, 4.4, 4.5, 5.5, 6.5_

- [x] 12. Gateway routes for catalogue and cards
  - [x] 12.1 Add `catalogue-service` and `cards-service` routes to `gateway/src/main/resources/application.yml`
    - Two new route blocks for `/api/v1/catalogue/**` and `/api/v1/cards/**` → `${ACCOUNT_URI:http://localhost:8083}` with `StripPrefix=2`, matching the existing `account-service` route style. Do NOT add any route for `/internal/**`. The `POST /accounts` reuses the existing `account-service` route.
    - _Requirements: 1.1, 4.1, 5.1_

- [x] 13. Checkpoint - full apply/open flows wired end to end
  - Ensure all tests pass and the catalogue, open-account, and card flows are reachable through the gateway. Ask the user if questions arise.

- [ ] 14. Integration and regression tests (wiring everything together)
  - [ ]* 14.1 `CatalogueIntegrationTest` (account-service)
    - GET `/catalogue` returns four entries with correct fields; request without `customer_ref` claim → 403.
    - _Requirements: 1.1, 1.5_
  - [ ]* 14.2 `OpenAccountIntegrationTest` (account-service)
    - Open INVESTMENT/TREASURES → 201 with fields (stubbed/mock `PaymentMirrorClient` success); duplicate → 409; unknown type → 400; no claim → 403; Treasures below threshold → 422; throwing mirror client → 502 with no persisted account row.
    - _Requirements: 2.1, 2.3, 2.5, 2.6, 2.7, 2.8, 3.1, 3.4, 3.6, 3.9_
  - [ ]* 14.3 `CardIntegrationTest` (account-service)
    - Apply → 201 with masked `cardRef`; duplicate → 409; unknown code → 400; no claim → 403; list returns only the caller's cards (empty collection when none); get a not-owned/absent card → 404 identical in both cases.
    - _Requirements: 4.1, 4.4, 4.5, 4.6, 4.7, 5.1, 5.2, 5.5, 5.6_
  - [ ]* 14.4 Transfer type-agnostic case + Property 17 (payment-service)
    - Add a `PaymentTransferIntegrationTest` case transferring between an INVESTMENT and a CURRENT account; add **Property 17: Transfers are account-type-agnostic** as a jqwik property over account-type combinations. _Validates: Requirements 7.3, 7.4_
  - [ ]* 14.5 Property 16 - existing listing preserved (account-service)
    - **Property 16: Existing listing is preserved when no new products are held** — _Validates: Requirements 7.2_; confirm `AccountOwnershipIntegrationTest` and `AccountServiceApplicationTests` (context load with `ddl-auto=validate` + Flyway after V5) still pass.
    - _Requirements: 7.1, 7.2, 7.5, 7.6_
  - [ ]* 14.6 Gateway route test
    - Assert `/api/v1/catalogue/**` and `/api/v1/cards/**` route to account-service with the prefix stripped, in the style of existing gateway tests; confirm `/internal/**` is not routed.
    - _Requirements: 1.1, 4.1, 5.1_

- [x] 15. Final checkpoint - ensure the full suite is green
  - Run the full build and all property, example, and integration tests across account-service, payment-service, and gateway; confirm existing tests still pass (Req 7). Ask the user if questions arise.

## Notes

- Tasks marked with `*` are optional (tests) and can be skipped for a faster MVP, but the
  17 correctness properties and listed integration tests are the design's validation
  strategy and are strongly recommended.
- Each task references the specific requirement sub-clauses (and design Properties where
  relevant) it satisfies, for traceability.
- Property tests live in `*Properties.java` files, each tagged
  `@Tag("Feature: new-bank-products, Property n")` with `@Property(tries >= 100)`, using the
  jqwik harness added in task 1.1.
- Option A dual-write: the mirror call happens before the local commit so a failure rolls
  the open back with no orphan; the idempotent compensating `DELETE` covers only the rare
  "mirror succeeded, commit failed" path.
- The payment-service `/internal/accounts` endpoints are service-to-service only and must
  never be exposed through the gateway.

## Task Dependency Graph

```json
{
  "waves": [
    { "id": 0, "tasks": ["1.1", "2.1", "3.1", "4.1"] },
    { "id": 1, "tasks": ["2.2", "2.3", "3.2", "4.2", "9.1", "11.1"] },
    { "id": 2, "tasks": ["3.3", "4.3", "5.1", "12.1"] },
    { "id": 3, "tasks": ["7.1", "8.1"] },
    { "id": 4, "tasks": ["7.2", "7.3", "8.2", "10.1"] },
    { "id": 5, "tasks": ["8.3", "10.2"] },
    { "id": 6, "tasks": ["10.3", "10.4"] },
    { "id": 7, "tasks": ["14.1", "14.2", "14.3", "14.4", "14.5", "14.6"] }
  ]
}
```
