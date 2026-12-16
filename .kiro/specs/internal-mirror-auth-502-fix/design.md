# Internal Mirror Auth 502 Bugfix Design

## Overview

Opening a new deposit product through the gateway fails with `502 MIRROR_UNAVAILABLE`
for every open that passes business validation and reaches the payment-service mirror
write, even though payment-service is healthy. The root cause is an authentication
gap, not a payment-service outage: account-service's `PaymentMirrorRestClient` calls
`POST /internal/accounts` on payment-service with **no** `Authorization` header, and
payment-service applies the shared `ResourceServerSecurityConfig` whose
`.anyRequest().authenticated()` rejects the unauthenticated service-to-service call
with `401` before `InternalAccountController` is reached. `RestClient` surfaces the
`401` as a `RestClientResponseException`, which the `createMirror` catch block
converts to `BusinessException("MIRROR_UNAVAILABLE", ...)` → `502`.

The fix has two parts:

1. **Primary (auth gap):** Add a NEW dedicated `SecurityFilterChain` *local to
   payment-service* (`InternalEndpointSecurityConfig`) that is scoped to `/internal/**`
   via `http.securityMatcher("/internal/**")`, runs at `@Order(Ordered.HIGHEST_PRECEDENCE)`,
   and `permitAll()`s those paths with no JWT. The shared `ResourceServerSecurityConfig`
   stays completely unmodified and continues to govern every other path on
   payment-service and every path on the other services.
2. **Secondary (observability):** Improve `PaymentMirrorRestClient` logging so a
   `RestClientResponseException` records the upstream HTTP status and a bounded response
   body at WARN, while transport errors still log the exception class name. The thrown
   `BusinessException("MIRROR_UNAVAILABLE", ...)` and its user-safe message are unchanged.

The strategy is deliberately minimal and targeted: it changes only the security
posture of `/internal/**` on payment-service and the log detail in the mirror client.
It does not touch the open-account decision logic, the dual-write/rollback contract,
the exception-to-HTTP mapping, or the gateway routing.

## Glossary

- **Bug_Condition (C)**: A valid open-account request that passes all business
  validation and reaches the payment-service mirror write while payment-service is
  genuinely healthy and reachable. Under C the mirror call is rejected with `401`
  and surfaced as `502`.
- **Property (P)**: For inputs satisfying C, the open now succeeds end to end —
  `201 Created` with the created account body, and a payment-service mirror row
  exists for the new account number.
- **Preservation**: Every request that does NOT satisfy C keeps its exact current
  status and behavior (`409`/`400`/`422`/`403`, genuine-outage `502` with rollback,
  idempotency, gateway isolation of `/internal`, and the shared security chain for
  all other paths/services).
- **F / F'**: F is the account-service open flow before the fix (mirror rejected
  with `401` → `502`); F' is the flow after the fix (`/internal/**` permitted on
  payment-service → mirror authorized).
- **`ResourceServerSecurityConfig`**: The shared security chain in `security-adapters`,
  `@Import`ed by payment-service (and account/customer/transaction/ai). JWT-protected
  with `.anyRequest().authenticated()`; its `@Bean` has **no** `@Order`.
- **`InternalEndpointSecurityConfig`**: The NEW payment-service-local `@Configuration`
  introduced by this fix; a high-precedence, path-scoped `SecurityFilterChain` for
  `/internal/**`.
- **`PaymentMirrorRestClient`**: account-service `RestClient` wrapper over
  payment-service's `/internal/accounts` endpoints; maps upstream/transport failures
  to `MIRROR_UNAVAILABLE`.
- **`OpenAccountService`**: account-service orchestration of validation precedence and
  the Option A dual-write; untouched by this fix.

## Bug Details

### Bug Condition

The bug manifests whenever an open-account request clears every business check
(`customer_ref` present, product known, not a duplicate, eligible) and therefore
reaches `paymentMirrorClient.createMirror(...)`, while payment-service is actually
up. The mirror `POST /internal/accounts` carries no bearer token, so the shared
resource-server chain rejects it with `401` before the controller runs; the client
converts that into `MIRROR_UNAVAILABLE` → `502`.

**Formal Specification:**
```
FUNCTION isBugCondition(X)
  INPUT:  X of type OpenAccountRequest
  OUTPUT: boolean

  RETURN passesAllValidation(X)      // customer ref present, known product,
                                     // not duplicate, eligible
         AND reachesMirrorWrite(X)   // execution reaches createMirror(...)
         AND paymentServiceHealthy() // payment-service is up and reachable
END FUNCTION
```

### Examples

- `POST /api/v1/accounts {"accountType":"INVESTMENT"}` for an eligible customer who
  does not hold INVESTMENT — expected `201 Created` + mirror row; actual `502 MIRROR_UNAVAILABLE`.
- `POST /api/v1/accounts {"accountType":"TREASURES"}` for an eligible customer who
  does not hold TREASURES — expected `201 Created` + mirror row; actual `502`.
- `POST /api/v1/accounts {"accountType":"CURRENT"}` for a customer who already holds
  CURRENT — `409 DUPLICATE_PRODUCT` (correct; short-circuits before the mirror call,
  which is why it does not exhibit the bug and proves auth/routing/request shape are fine).
- Edge case: any valid open for a product not yet held reaches the mirror write and
  currently fails `502`, regardless of deposit type.

## Expected Behavior

### Preservation Requirements

**Unchanged Behaviors:**
- Decision precedence and all non-success outcomes of `OpenAccountService.open(...)`:
  `NO_CUSTOMER_REF` → 403, `UNKNOWN_PRODUCT` → 400, `DUPLICATE_PRODUCT` → 409,
  `NOT_ELIGIBLE` → 422 (these are unchanged because `OpenAccountService` is not modified).
- Dual-write atomicity: a **genuine** payment-service non-2xx or transport failure for
  a valid open still throws `MIRROR_UNAVAILABLE` → `502` and rolls back the open with
  no orphan account-service row; the compensating `deleteMirror(...)` path is untouched.
- Idempotency of `createMirror` / `deleteMirror` on `account_number`.
- `/internal/**` remains unreachable through the gateway (no `/internal` route in
  gateway `application.yml`).
- The shared `ResourceServerSecurityConfig` continues to require a bearer token for
  every non-`/internal` path on payment-service and every path on the other services.
- The user-safe `MIRROR_UNAVAILABLE` message returned to callers is unchanged.

**Scope:**
All inputs that do NOT satisfy the bug condition must be completely unaffected. This
includes any request that short-circuits before the mirror write (validation failures),
any genuine downstream failure, and any request to a non-`/internal` path on any service.

The concrete correct behavior for inputs that DO satisfy the bug condition is defined
in Property 1 below.

## Hypothesized Root Cause

Confirmed by code inspection; listed by contributing factor:

1. **Missing service-to-service authorization on `/internal/**` (primary).**
   payment-service `@Import`s `ResourceServerSecurityConfig`, whose single filter chain
   permits only `/actuator/health/**`, `/actuator/info`, `/v3/api-docs/**`, Swagger, and
   `OPTIONS`, then `.anyRequest().authenticated()`. `/internal/**` falls under
   `authenticated()`, so the token-less mirror call is rejected with `401`.

2. **Mirror client sends no credentials.** `PaymentMirrorRestClient` issues
   `POST /internal/accounts` with only `Content-Type: application/json`; there is no
   bearer header and no service identity, so the shared chain cannot authenticate it.

3. **Error masking in the client (secondary).** The `catch (RestClientException)` block
   logs only `ex.getClass().getSimpleName()` and discards the upstream HTTP status/body,
   so the real `401` is invisible and is reported to callers as an opaque `502`.

The chosen remedy addresses (1) by permitting `/internal/**` on payment-service with a
dedicated chain (rather than attaching credentials in account-service), because these
endpoints are internal-only and never exposed through the gateway; and addresses (3)
with richer, bounded logging. Factor (2) is intentionally left as-is for this fix:
hardening the service-to-service trust boundary (shared secret / mTLS / network policy)
is recommended future work, see "Security Posture".

### Spring Security multiple-filter-chain ordering

Spring Security supports multiple `SecurityFilterChain` beans. For each request it walks
the ordered list of chains and dispatches the request to the **first** chain whose
`securityMatcher` matches; only that chain's rules apply. Ordering is controlled by
`@Order` (lower value = higher precedence); beans without `@Order` default to
`Ordered.LOWEST_PRECEDENCE`.

- The NEW `InternalEndpointSecurityConfig` chain has `securityMatcher("/internal/**")`
  and `@Order(Ordered.HIGHEST_PRECEDENCE)`. It is consulted first and matches only
  `/internal/**`.
- The shared `ResourceServerSecurityConfig` chain has **no** `securityMatcher` (so it
  matches everything) and **no** `@Order` (so it defaults to lowest precedence).

Therefore, for `/internal/**` requests the high-precedence, path-scoped chain wins and
applies `permitAll()`; for every other path the internal chain does not match and the
request falls through to the shared chain, which enforces the bearer token exactly as
before. Because the shared chain is evaluated last and matches all remaining paths, no
other service or path changes behavior.

### Security Posture

`/internal/**` is service-to-service only and is never routed through the gateway
(confirmed: gateway `application.yml` has no `/internal` route and must stay that way).
`permitAll()` on the internal chain therefore does not expose these endpoints to external
clients — only callers on the internal network (i.e. account-service) can reach them.
Defense-in-depth hardening of the internal trust boundary — a shared secret / signed
service token, mTLS between services, or a Kubernetes/network policy restricting ingress
to `/internal/**` — is **recommended future work and out of scope** for this bugfix.

## Correctness Properties

Property 1: Bug Condition - Valid Open Reaches Mirror and Succeeds

_For any_ input where the bug condition holds (isBugCondition returns true) — a valid
open-account request that reaches the mirror write while payment-service is healthy —
the fixed flow SHALL return `201 Created` with the created account body AND a
payment-service mirror row SHALL exist for the new account number (the token-less
`POST /internal/accounts` is accepted rather than rejected with `401`).

**Validates: Requirements 2.1, 2.2, 2.3**

Property 2: Preservation - Non-Bug-Condition Behavior Unchanged

_For any_ input where the bug condition does NOT hold (isBugCondition returns false),
the fixed system SHALL produce the same result as the original system, preserving:
validation outcomes (`NO_CUSTOMER_REF`→403, `UNKNOWN_PRODUCT`→400, `DUPLICATE_PRODUCT`→409,
`NOT_ELIGIBLE`→422), genuine-outage behavior (`MIRROR_UNAVAILABLE`→502 with dual-write
rollback and no orphan row), idempotency of mirror create/delete, gateway isolation of
`/internal/**`, and the shared bearer-token requirement on all non-`/internal` paths and
all other services.

**Validates: Requirements 3.1, 3.2, 3.3, 3.4, 3.5, 3.6, 3.7, 3.8, 3.9, 3.10**

Property 3: Diagnosable Mirror Failure Logging

_For any_ mirror call that fails with a `RestClientResponseException`, the fixed
`PaymentMirrorRestClient` SHALL log the upstream HTTP status (and a bounded response body
when present) at WARN, without leaking secrets, while still throwing
`MIRROR_UNAVAILABLE` with its unchanged user-safe message.

**Validates: Requirements 2.4**

## Fix Implementation

### Change 1 (Primary) — New dedicated internal-paths security chain on payment-service

**File (NEW):** `payment-service/src/main/java/sg/edu/rp/sandbox/payment/config/InternalEndpointSecurityConfig.java`

**Class:** `sg.edu.rp.sandbox.payment.config.InternalEndpointSecurityConfig`

**Specific Changes:**
1. **Annotate the class** with `@Configuration`.
2. **Declare a `SecurityFilterChain` `@Bean`** annotated `@Order(Ordered.HIGHEST_PRECEDENCE)`
   so it is evaluated before the shared chain.
3. **Scope it to internal paths** with `http.securityMatcher("/internal/**")` so the chain
   governs ONLY internal paths.
4. **Disable CSRF** (`csrf(csrf -> csrf.disable())`) and set
   `SessionCreationPolicy.STATELESS`, matching the shared chain's stateless posture.
5. **Permit all internal requests** with `authorizeHttpRequests(auth -> auth.anyRequest().permitAll())`.
6. **Do NOT configure `oauth2ResourceServer`** — this chain performs no JWT validation.

Illustrative shape (final form follows repo conventions):
```java
@Configuration
public class InternalEndpointSecurityConfig {

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    SecurityFilterChain internalSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                .securityMatcher("/internal/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
        return http.build();
    }
}
```

No change to `PaymentServiceApplication` is required: it continues to `@Import`
`ResourceServerSecurityConfig`, and the new `@Configuration` in the payment-service base
package is component-scanned automatically.

### Change 2 (Secondary) — Richer, bounded mirror failure logging

**File (MODIFIED):** `account-service/src/main/java/sg/edu/rp/sandbox/account/PaymentMirrorRestClient.java`

**Methods:** `createMirror(...)` and `deleteMirror(...)`

**Specific Changes:**
1. **Add a specific catch for `RestClientResponseException`** (which extends
   `RestClientException`) placed BEFORE the broader `catch (RestClientException)` so it
   takes precedence for HTTP error responses.
2. **Log the upstream status and a bounded body** at WARN, e.g. `ex.getStatusCode()` and a
   length-capped `ex.getResponseBodyAsString()` (truncate to a small bound, e.g. 512 chars)
   so logs stay diagnosable without dumping large/sensitive payloads.
3. **Keep the broader `catch (RestClientException)`** for transport errors (timeouts,
   connection refused) logging `ex.getClass().getSimpleName()` as today.
4. **Throw the unchanged `BusinessException(MIRROR_UNAVAILABLE, ...)`** with the identical
   user-safe message in both catch blocks — no behavior change, only richer logs.
5. **No secret leakage:** log only status and a bounded response body; never log request
   bodies, tokens, or credentials.

This is purely additive observability; the control flow (any failure → `MIRROR_UNAVAILABLE`)
and the message text are identical to before, preserving the dual-write rollback contract.

### Files changed

- **NEW:** `payment-service/.../payment/config/InternalEndpointSecurityConfig.java`
  (dedicated high-precedence `/internal/**` `permitAll` chain).
- **MODIFIED:** `account-service/.../account/PaymentMirrorRestClient.java`
  (specific `RestClientResponseException` logging; broader transport-error catch retained).
- **UNCHANGED:** `ResourceServerSecurityConfig` (shared by account/customer/transaction/ai),
  `OpenAccountService` (precedence + dual-write), `GlobalExceptionHandler`
  (`MIRROR_UNAVAILABLE`→502 mapping), gateway `application.yml` (no `/internal` route).

## Testing Strategy

### Validation Approach

Two-phase approach: first surface counterexamples that demonstrate the bug on the
UNFIXED code, then verify the fix resolves the bug and preserves all other behavior.
Tests follow the existing repo style — `@SpringBootTest` + `@AutoConfigureMockMvc` with
`MockMvc`, a `@TestConfiguration` providing a mock `JwtDecoder`, `@TestPropertySource`
setting `spring.security.oauth2.resourceserver.jwt.issuer-uri`, and the
`SecurityMockMvcRequestPostProcessors.jwt()` post-processor for authenticated calls
(as in `PaymentTransferIntegrationTest` and `AccountOwnershipIntegrationTest`). The
account-service mirror behavior is tested through the `PaymentMirrorClient` interface
seam, consistent with how `OpenAccountService` depends on `PaymentMirrorClient`.

### Exploratory Bug Condition Checking

**Goal:** Surface counterexamples that demonstrate the bug BEFORE implementing the fix,
and confirm the root-cause hypothesis (token-less `/internal/**` call rejected by the
shared chain). If refuted, re-hypothesize.

**Test Plan:** In payment-service, drive `/internal/**` with MockMvc and **no**
authentication and assert the service-to-service endpoints are reachable. On the UNFIXED
code these fail with `401`, confirming the auth gap.

**Test Cases:**
1. **Create reachable without token:** `POST /internal/accounts` with a valid body and no
   bearer → expect `200`/`201` (will FAIL with `401` on unfixed code).
2. **Delete reachable without token:** `DELETE /internal/accounts/{n}` with no bearer →
   expect `204` (will FAIL with `401` on unfixed code).
3. **Non-internal path still protected:** a non-`/internal` payment-service path with no
   bearer → expect `401` (passes on unfixed code; guards against over-permitting).

**Expected Counterexamples:**
- `POST`/`DELETE /internal/...` return `401` instead of `200/201/204`.
- Cause: `/internal/**` governed by the shared `.anyRequest().authenticated()` chain.

### Fix Checking

**Goal:** For all inputs where the bug condition holds, the fixed system produces the
expected behavior.

**Pseudocode:**
```
FOR ALL X WHERE isBugCondition(X) DO
  result := open_fixed(X)
  ASSERT result.status = 201
     AND result.body  = createdAccount(X)
     AND mirrorRowExists(result.accountNumber)
END FOR
```

Concretely: after the fix, payment-service tests 1 and 2 above return `200/201` and `204`;
and the end-to-end happy path (Known-Good Verification Path) returns `201` with the created
account and the mirror row present.

### Preservation Checking

**Goal:** For all inputs where the bug condition does NOT hold, the fixed system behaves
identically to the original.

**Pseudocode:**
```
FOR ALL X WHERE NOT isBugCondition(X) DO
  ASSERT open_original(X) = open_fixed(X)
END FOR
```

**Testing Approach:** Property-based testing is preferred for preservation because
preservation is a universal property over the non-bug input domain; generating many inputs
catches edge cases that fixed examples miss. Where a property-based harness is impractical,
scope to representative cases per outcome.

**Test Plan:** Observe behavior on UNFIXED code for each non-bug outcome, then write tests
(property-based where feasible) asserting those observed outcomes still hold after the fix.

**Test Cases:**
1. **Validation outcomes preserved (account-service):** `DUPLICATE_PRODUCT`→409,
   `UNKNOWN_PRODUCT`→400, `NOT_ELIGIBLE`→422, `NO_CUSTOMER_REF`→403 — unchanged because
   `OpenAccountService` is not modified.
2. **Genuine outage preserved (account-service):** with a stubbed `PaymentMirrorClient`
   that simulates a real non-2xx/transport failure, the open still maps to
   `MIRROR_UNAVAILABLE`→502 and rolls back with no orphan row.
3. **Mirror logging improvement (account-service):** `createMirror` maps a stubbed genuine
   upstream failure (non-2xx / transport) to `MIRROR_UNAVAILABLE`, and the improved logging
   captures the upstream status (verify via a log capture / assertion seam), using the
   `PaymentMirrorClient` interface seam.
4. **Non-internal path still protected (payment-service):** reaffirm a non-`/internal` path
   returns `401` without a token after the fix.
5. **Gateway isolation preserved:** `/internal/**` has no gateway route (static
   confirmation that gateway `application.yml` is unchanged).
6. **Full reactor green:** `OpenAccountService` precedence/eligibility suite and the full
   reactor suite stay green (Req 3.10).

### Unit Tests

- `PaymentMirrorRestClient`: `RestClientResponseException` path logs status + bounded body
  and throws `MIRROR_UNAVAILABLE`; transport `RestClientException` path logs class name and
  throws `MIRROR_UNAVAILABLE`; user-safe message unchanged.
- `InternalEndpointSecurityConfig`: chain is scoped to `/internal/**` and permits all.

### Property-Based Tests

- Preservation over the non-bug input domain: for randomized non-`/internal` requests, the
  bearer-token requirement and status codes are unchanged after the fix.
- Mirror client: for randomized upstream error statuses, the mapping to
  `MIRROR_UNAVAILABLE` and the user-safe message are invariant while the logged status
  reflects the input.

### Integration Tests

- **payment-service:** `POST /internal/accounts` and `DELETE /internal/accounts/{n}`
  reachable WITHOUT a bearer token (expect `200/201/204`, not `401`), AND a non-`/internal`
  path still requires a token (`401` without).
- **account-service:** `createMirror` maps a stubbed genuine upstream failure to
  `MIRROR_UNAVAILABLE` via the `PaymentMirrorClient` seam, improved logging captures the status.
- **End-to-end happy path (Known-Good Verification Path):** a valid open for a product the
  customer does not yet hold returns `201 Created` with the account body and the mirror row
  exists for the new `account_number`.
- **Preservation:** `OpenAccountService` precedence/eligibility behavior and the full
  reactor suite remain green.
