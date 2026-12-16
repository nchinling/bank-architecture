# Bugfix Requirements Document

## Introduction

Opening a new deposit product through the gateway fails with `502 MIRROR_UNAVAILABLE`
whenever the open-account request passes all business validation and reaches the
payment-service mirror write. In a single observed session, `POST /api/v1/accounts`
returned `502` for `INVESTMENT` and `TREASURES` (both new products), while `CURRENT`
correctly returned `409 DUPLICATE_PRODUCT`. The correct `409` proves auth, routing,
and request shape are all fine.

Root cause (confirmed by code inspection):

1. `account-service` `OpenAccountService.open(...)` validates in order
   (NO_CUSTOMER_REF → UNKNOWN_PRODUCT → DUPLICATE_PRODUCT → NOT_ELIGIBLE) and then
   performs the Option A dual-write: `accountRepository.save(...)` followed by
   `paymentMirrorClient.createMirror(...)`.
2. `PaymentMirrorRestClient.createMirror(...)` calls `POST http://localhost:8085/internal/accounts`
   with only `Content-Type: application/json` and **no** `Authorization` bearer header.
3. payment-service imports the shared `ResourceServerSecurityConfig`
   (`.anyRequest().authenticated()`), which permits only actuator health/info,
   api-docs, swagger, and `OPTIONS`. `/internal/**` is not permitted, so the
   unauthenticated mirror call is rejected with `401` before reaching
   `InternalAccountController`.
4. `RestClient` turns the `401` into a `RestClientResponseException`; the catch
   block in `createMirror` discards the upstream status and throws
   `BusinessException("MIRROR_UNAVAILABLE", ...)`, which `GlobalExceptionHandler`
   maps to `502`.

Only new products surface the bug because existing products (e.g. SAVINGS/CURRENT
for the test customer) short-circuit at the `DUPLICATE_PRODUCT` check before the
mirror call. The defect affects **any** open that reaches the mirror write, not
just the new deposit types.

A secondary observability defect compounds the problem: `PaymentMirrorRestClient`
logs only `ex.getClass().getSimpleName()` and discards the upstream HTTP status and
body, so the real `401` cause is invisible in logs and the `502` hides the real
failure.

### Bug Condition and Properties (bug-condition methodology)

**Bug Condition C(X)** — inputs that trigger the bug:

```pascal
FUNCTION isBugCondition(X)
  INPUT:  X of type OpenAccountRequest
  OUTPUT: boolean

  // An open-account request that passes every business validation
  // (customer ref present, product known, not a duplicate, eligible)
  // and therefore reaches the payment-service mirror write, while
  // payment-service is actually healthy and reachable.
  RETURN passesAllValidation(X)
         AND reachesMirrorWrite(X)
         AND paymentServiceHealthy()
END FUNCTION
```

**F** = account-service open flow before the fix (mirror call rejected with 401,
surfaced as 502). **F'** = after the fix (`/internal/**` permitted on
payment-service; mirror call authorized).

**Property — Fix Checking** (desired behavior for buggy inputs):

```pascal
// For every valid open that reaches the mirror while payment-service is healthy,
// the open now succeeds end to end.
FOR ALL X WHERE isBugCondition(X) DO
  result ← open'(X)
  ASSERT result.status = 201
     AND result.body = createdAccount(X)
     AND mirrorRowExists(result.accountNumber)
END FOR
```

**Property — Preservation Checking** (non-buggy inputs unchanged):

```pascal
// Every request that does NOT satisfy the bug condition keeps its exact
// current behavior and status.
FOR ALL X WHERE NOT isBugCondition(X) DO
  ASSERT open(X) = open'(X)
END FOR
```

The preservation set covers: `DUPLICATE_PRODUCT` → 409, `UNKNOWN_PRODUCT` → 400,
`NOT_ELIGIBLE` → 422, `NO_CUSTOMER_REF` → 403, and a **genuine** payment-service
outage still → `502 MIRROR_UNAVAILABLE` (with dual-write rollback, no orphan row).

### Reproduction

1. Authenticate through the gateway as the test customer (who already has
   SAVINGS/CURRENT but not INVESTMENT/TREASURES).
2. `POST /api/v1/accounts` with `{"accountType":"INVESTMENT"}` → observed
   `502 MIRROR_UNAVAILABLE`.
3. `POST /api/v1/accounts` with `{"accountType":"TREASURES"}` (eligible customer)
   → observed `502 MIRROR_UNAVAILABLE`.
4. `POST /api/v1/accounts` with `{"accountType":"CURRENT"}` → `409 DUPLICATE_PRODUCT`
   (correct; confirms auth/routing/request shape are fine).

### Known-Good Verification Path (happy-path re-test for frontend)

After the fix, repeat step 2/3 for an eligible test customer with a product they do
not yet hold: `POST /api/v1/accounts` with `{"accountType":"INVESTMENT"}` must return
`201 Created` with the created account body, and the payment-service mirror row for
the new `account_number` must exist (verify via the internal mirror lookup / payment
data, not the gateway, since `/internal/**` is not routed through the gateway).

## Bug Analysis

### Current Behavior (Defect)

1.1 WHEN an open-account request passes all business validation and reaches the payment-service mirror write (e.g. a new INVESTMENT or TREASURES product for an eligible customer) THEN the system returns `502 MIRROR_UNAVAILABLE` even though payment-service is healthy
1.2 WHEN `PaymentMirrorRestClient.createMirror(...)` calls `POST /internal/accounts` on payment-service THEN the request carries no `Authorization` header and payment-service rejects it with `401` before `InternalAccountController` is reached
1.3 WHEN payment-service applies the shared `ResourceServerSecurityConfig` THEN the `/internal/**` service-to-service path falls under `.anyRequest().authenticated()` and is not permitted
1.4 WHEN the mirror call fails with an upstream HTTP error THEN `PaymentMirrorRestClient` logs only the exception simple-name and discards the upstream status and body, hiding the real `401` cause behind the generic `502`

### Expected Behavior (Correct)

2.1 WHEN an open-account request passes all business validation and reaches the payment-service mirror write while payment-service is healthy THEN the system SHALL return `201 Created` with the created account and a corresponding payment-service mirror row SHALL exist for the new account number
2.2 WHEN `PaymentMirrorRestClient.createMirror(...)` calls `POST /internal/accounts` THEN payment-service SHALL accept the service-to-service request on the internal network without requiring a bearer token
2.3 WHEN payment-service configures security THEN a dedicated, higher-precedence `SecurityFilterChain` SHALL match `/internal/**` and `permitAll()` (stateless, CSRF disabled), leaving the shared `ResourceServerSecurityConfig` chain untouched for all other paths and other services
2.4 WHEN a mirror call fails with a `RestClientResponseException` THEN `PaymentMirrorRestClient` SHALL log the upstream HTTP status (and body when present) so the failure is diagnosable, without leaking secrets

### Unchanged Behavior (Regression Prevention)

3.1 WHEN an open-account request targets a product the customer already holds THEN the system SHALL CONTINUE TO return `409 DUPLICATE_PRODUCT` before reaching the mirror call
3.2 WHEN an open-account request names an unknown product THEN the system SHALL CONTINUE TO return `400 UNKNOWN_PRODUCT`
3.3 WHEN an open-account request is for a customer below the product eligibility threshold (e.g. TREASURES for a below-threshold customer) THEN the system SHALL CONTINUE TO return `422 NOT_ELIGIBLE` and SHALL NOT reach the mirror call
3.4 WHEN an open-account request has no customer reference THEN the system SHALL CONTINUE TO return `403 NO_CUSTOMER_REF`
3.5 WHEN `OpenAccountService.open(...)` evaluates a request THEN it SHALL CONTINUE TO apply the decision precedence NO_CUSTOMER_REF → UNKNOWN_PRODUCT → DUPLICATE_PRODUCT → NOT_ELIGIBLE → dual-write/mirror unchanged
3.6 WHEN payment-service is genuinely unavailable or returns a real error for a valid open THEN the system SHALL CONTINUE TO surface `502 MIRROR_UNAVAILABLE` and SHALL CONTINUE TO roll back the open with no orphan account-service row (dual-write atomicity, Req 2.3 of new-bank-products)
3.7 WHEN `createMirror` or `deleteMirror` is retried for the same account number THEN the operations SHALL CONTINUE TO be idempotent on `account_number`
3.8 WHEN any client attempts to reach `/internal/**` through the gateway THEN it SHALL CONTINUE TO be unreachable (no `/internal` route in gateway `application.yml`; service-to-service only)
3.9 WHEN requests target any non-`/internal` path on payment-service or any path on other services THEN they SHALL CONTINUE TO be governed by the shared `ResourceServerSecurityConfig` (bearer token required) unchanged
3.10 WHEN the full `mvnw test` reactor runs THEN existing tests across all modules SHALL CONTINUE TO pass
