# Implementation Plan: internal-mirror-auth-502-fix

## Overview

This plan fixes the `502 MIRROR_UNAVAILABLE` that surfaces whenever an open-account request
passes all business validation and reaches the payment-service mirror write. The root cause
is an authentication gap: account-service's `PaymentMirrorRestClient` calls
`POST /internal/accounts` with no bearer token, and payment-service's shared
`ResourceServerSecurityConfig` (`.anyRequest().authenticated()`) rejects it with `401`, which
the mirror client surfaces as `502`.

The fix is small and surgical (see design `## Fix Implementation`):
- **Primary:** a NEW payment-service-local `InternalEndpointSecurityConfig` — a
  high-precedence `SecurityFilterChain` scoped to `/internal/**` that `permitAll()`s.
- **Secondary:** richer, bounded failure logging in account-service
  `PaymentMirrorRestClient` (log upstream status + bounded body on `RestClientResponseException`).

The task order follows the bugfix (explore-first) methodology from the design's
`## Testing Strategy`:

1. **Explore** — write bug-demonstrating tests against the UNFIXED code FIRST; they must FAIL
   with the `401`/`502` counterexample (this confirms the bug exists). **Do NOT fix anything
   while these fail.**
2. **Preserve** — observe current non-bug behaviour on the UNFIXED code and write tests that
   PASS on it (baseline to protect).
3. **Implement** — apply the two-part fix.
4. **Validate** — re-run the explore tests (now green: `200/201`, `204`) and the preservation
   tests (still green), then the full reactor.

> IMPORTANT: Exploration tests are written and run BEFORE any production code is changed, and
> are expected to FAIL on the unfixed code. That failure is the counterexample that proves the
> bug — do not attempt to make them pass until the fix task.

Conventions followed from the existing code (see `PaymentTransferIntegrationTest`,
`AccountOwnershipIntegrationTest`): `@SpringBootTest` + `@AutoConfigureMockMvc` + `MockMvc`,
a `@TestConfiguration` providing a mock `JwtDecoder`, `@TestPropertySource` setting
`spring.security.oauth2.resourceserver.jwt.issuer-uri`, and
`SecurityMockMvcRequestPostProcessors.jwt()` for authenticated calls. account-service mirror
behaviour is exercised through the `PaymentMirrorClient` interface seam, as `OpenAccountService`
depends on it.

## Tasks

- [x] 1. Write bug-condition exploration tests for payment-service `/internal/**` (BEFORE the fix)
  - **Property 1: Bug Condition** - Valid Open Reaches Mirror and Succeeds
  - **CRITICAL**: Write and run these tests against the UNFIXED code. They MUST FAIL with `401`
    - failure is the counterexample that confirms the auth gap. **Do NOT change any production
    code to make them pass in this task.**
  - **GOAL**: Surface the counterexample (`/internal/**` rejected with `401` by the shared
    `.anyRequest().authenticated()` chain) and confirm the root-cause hypothesis.
  - Create a payment-service integration test (e.g.
    `payment-service/src/test/java/sg/edu/rp/sandbox/payment/InternalEndpointSecurityIntegrationTest.java`)
    in the existing style: `@SpringBootTest` + `@AutoConfigureMockMvc` + `MockMvc`,
    `@TestConfiguration` mock `JwtDecoder`, `@TestPropertySource` issuer-uri.
  - Test cases (no bearer token, i.e. no `.with(jwt())`):
    1. **Create reachable without token**: `POST /internal/accounts` with a valid body and NO
       bearer → asserts `2xx` (`200`/`201`). On unfixed code this FAILS with `401`.
    2. **Delete reachable without token**: `DELETE /internal/accounts/{n}` with NO bearer →
       asserts `204`. On unfixed code this FAILS with `401`.
  - Run on the UNFIXED code. **EXPECTED OUTCOME**: cases 1-2 FAIL with `401`.
  - Document the observed counterexamples (status `401` instead of `200/201/204`, caused by
    `/internal/**` falling under the shared authenticated chain).
  - Mark complete when the tests are written, run, and the `401` failures are documented.
  - _Requirements: 1.1, 1.2, 1.3, 2.2, 2.3_ · _Validates design Property 1_

- [x] 2. Write the over-permit guard test (BEFORE the fix, passes on unfixed code)
  - **Property 2: Preservation** - Non-`/internal` Paths Still Require a Token
  - This is a preservation/guard test: it protects against the fix over-permitting beyond
    `/internal/**`.
  - In the same payment-service test class, add:
    3. **Non-internal path still protected**: a non-`/internal` payment-service path (e.g.
       `POST /payments/transfers`) with NO bearer → asserts `401`.
  - Run on the UNFIXED code. **EXPECTED OUTCOME**: PASSES (`401`) — this is the baseline the
    fix must not change.
  - Mark complete when written, run, and passing on unfixed code.
  - _Requirements: 3.9_ · _Validates design Property 2_

- [x] 3. Write preservation tests for account-service mirror behaviour (BEFORE the fix)
  - **Property 2: Preservation** - Non-Bug-Condition Behaviour Unchanged
  - **IMPORTANT**: Follow the observation-first methodology — observe current behaviour on the
    UNFIXED account-service code, then assert those observed outcomes.
  - **GOAL**: Lock in the behaviour that must stay identical after the fix.

  - [x] 3.1 Validation-outcome preservation tests (`OpenAccountService` untouched)
    - Through the account-service open flow (using the `PaymentMirrorClient` interface seam so
      the mirror is not actually called for short-circuit cases), observe and assert:
      `DUPLICATE_PRODUCT`→409, `UNKNOWN_PRODUCT`→400, `NOT_ELIGIBLE`→422, `NO_CUSTOMER_REF`→403.
    - Run on UNFIXED code. **EXPECTED OUTCOME**: PASSES (these short-circuit before the mirror
      call and are unaffected because `OpenAccountService` is not modified).
    - _Requirements: 3.1, 3.2, 3.3, 3.4, 3.5_ · _Validates design Property 2_

  - [x] 3.2 Genuine-outage preservation test (dual-write rollback, no orphan)
    - With a stubbed `PaymentMirrorClient` that simulates a genuine non-2xx/transport failure,
      assert the open still maps to `MIRROR_UNAVAILABLE`→502 and rolls back with no orphan
      account-service row.
    - Run on UNFIXED code. **EXPECTED OUTCOME**: PASSES (baseline genuine-failure behaviour).
    - _Requirements: 3.6, 3.7_ · _Validates design Property 2_

  - [x] 3.3 `PaymentMirrorRestClient` baseline logging/mapping test
    - Observe the current `PaymentMirrorRestClient.createMirror(...)` behaviour: a stubbed
      genuine upstream failure maps to `MIRROR_UNAVAILABLE` with the unchanged user-safe
      message (capture logs via a log-capture seam / `ListAppender` for later comparison).
    - Run on UNFIXED code. **EXPECTED OUTCOME**: PASSES (records the baseline message/mapping
      the fix must preserve).
    - _Requirements: 3.6_ · _Validates design Property 2, Property 3_

- [x] 4. Apply the fix

  - [x] 4.1 PRIMARY — add `InternalEndpointSecurityConfig` to payment-service
    - Create NEW class
      `payment-service/src/main/java/sg/edu/rp/sandbox/payment/config/InternalEndpointSecurityConfig.java`,
      `sg.edu.rp.sandbox.payment.config.InternalEndpointSecurityConfig`, annotated `@Configuration`.
    - Declare a `@Bean SecurityFilterChain` annotated `@Order(Ordered.HIGHEST_PRECEDENCE)` that:
      `http.securityMatcher("/internal/**")`; CSRF disabled (`csrf(csrf -> csrf.disable())`);
      `SessionCreationPolicy.STATELESS`; `authorizeHttpRequests(auth -> auth.anyRequest().permitAll())`;
      and configures NO `oauth2ResourceServer` (no JWT validation on this chain).
    - Leave `ResourceServerSecurityConfig`
      (`security-adapters/.../security/ResourceServerSecurityConfig.java`) and
      `PaymentServiceApplication` UNCHANGED — the new `@Configuration` in the payment base
      package is component-scanned automatically.
    - _Bug_Condition: isBugCondition(X) from design (token-less `/internal/**` rejected `401`)_
    - _Expected_Behavior: Property 1 — token-less `POST`/`DELETE /internal/accounts` accepted_
    - _Preservation: shared chain unchanged for all non-`/internal` paths and other services_
    - _Requirements: 2.2, 2.3, 3.8, 3.9_

  - [x] 4.2 SECONDARY — richer bounded logging in account-service `PaymentMirrorRestClient`
    - Modify
      `account-service/src/main/java/sg/edu/rp/sandbox/account/PaymentMirrorRestClient.java`
      (`createMirror(...)` and `deleteMirror(...)`):
      add a specific `catch (RestClientResponseException ex)` placed BEFORE the broader
      `catch (RestClientException ex)`, logging `ex.getStatusCode()` and a length-bounded (e.g.
      512-char) `ex.getResponseBodyAsString()` at WARN.
    - Keep the broader `catch (RestClientException ex)` logging `ex.getClass().getSimpleName()`
      for transport errors as today.
    - In BOTH catch blocks, still throw `BusinessException("MIRROR_UNAVAILABLE", ...)` with the
      identical, unchanged user-safe message. Log only status + bounded body — never request
      bodies, tokens, or credentials (no secret leakage).
    - _Expected_Behavior: Property 3 — diagnosable WARN log with upstream status + bounded body_
    - _Preservation: control flow (any failure → `MIRROR_UNAVAILABLE`) and message text unchanged_
    - _Requirements: 2.4_

- [x] 5. Fix-checking — re-run the payment-service exploration tests (now green)
  - **Property 1: Expected Behavior** - Valid Open Reaches Mirror and Succeeds
  - **IMPORTANT**: Re-run the SAME tests from tasks 1 and 2 — do NOT write new tests.
  - Run the payment-service `InternalEndpointSecurityIntegrationTest`.
  - **EXPECTED OUTCOME**:
    - Case 1 (`POST /internal/accounts`, no token) → now `200/201` (was `401`).
    - Case 2 (`DELETE /internal/accounts/{n}`, no token) → now `204` (was `401`).
    - Case 3 (non-`/internal` path, no token) → STILL `401` (over-permit guard holds).
  - Confirms the bug condition is fixed and the fix did not over-permit beyond `/internal/**`.
  - _Requirements: 2.1, 2.2, 2.3, 3.9_ · _Validates design Property 1, Property 2_

- [ ] 6. Preservation-checking — re-run the account-service preservation tests (still green)
  - **Property 2: Preservation** - Non-Bug-Condition Behaviour Unchanged
  - **IMPORTANT**: Re-run the SAME tests from task 3 — do NOT write new tests.
  - Run tasks 3.1, 3.2, 3.3.
  - **EXPECTED OUTCOME**: all PASS (no regressions):
    - Validation outcomes unchanged: `DUPLICATE_PRODUCT`→409, `UNKNOWN_PRODUCT`→400,
      `NOT_ELIGIBLE`→422, `NO_CUSTOMER_REF`→403 (`OpenAccountService` untouched).
    - Genuine upstream failure still maps to `MIRROR_UNAVAILABLE`→502 with rollback, no orphan row.
    - `PaymentMirrorRestClient`: `RestClientResponseException` path now logs status + bounded
      body and throws `MIRROR_UNAVAILABLE`; transport `RestClientException` path logs class name
      and throws `MIRROR_UNAVAILABLE`; the user-safe message is unchanged.
  - _Requirements: 3.1, 3.2, 3.3, 3.4, 3.5, 3.6, 3.7, 3.8, 3.9_ · _Validates design Property 2, Property 3_

- [ ]* 7. Optional/extended tests (recommended by the design's testing strategy)
  - [ ]* 7.1 `InternalEndpointSecurityConfig` unit/slice test
    - Assert the chain is scoped to `/internal/**` and permits all; reaffirm a non-`/internal`
      path still requires a token after the fix.
    - _Requirements: 2.3, 3.9_ · _Validates design Property 1, Property 2_
  - [ ]* 7.2 Property-based preservation over the non-`/internal` input domain
    - For randomized non-`/internal` payment-service requests, the bearer-token requirement and
      status codes are invariant after the fix.
    - _Requirements: 3.9_ · _Validates design Property 2_
  - [ ]* 7.3 Property-based mirror-client invariance
    - For randomized upstream error statuses, `PaymentMirrorRestClient` mapping to
      `MIRROR_UNAVAILABLE` and the user-safe message are invariant while the logged status
      reflects the input.
    - _Requirements: 2.4, 3.6_ · _Validates design Property 2, Property 3_
  - [ ]* 7.4 Gateway isolation static check
    - Confirm `gateway/src/main/resources/application.yml` has no `/internal` route (unchanged);
      `/internal/**` remains unreachable through the gateway.
    - _Requirements: 3.8_ · _Validates design Property 2_

- [x] 8. Final verification checkpoint
  - Run the full reactor from the workspace root: `./mvnw test` (Windows: `mvnw.cmd test`),
    covering account-service, payment-service, gateway, and all other modules.
  - **EXPECTED OUTCOME**: the full suite stays GREEN (Req 3.10) — the new exploration tests now
    pass, preservation tests still pass, and all pre-existing tests across modules still pass.
  - Then perform the manual/frontend happy-path re-test (Known-Good Verification Path from
    `bugfix.md`): authenticate as an eligible test customer who does not yet hold the product,
    `POST /api/v1/accounts {"accountType":"INVESTMENT"}` → expect `201 Created` with the created
    account body, and confirm the payment-service mirror row for the new `account_number` exists
    (verify via the internal mirror lookup / payment data, NOT the gateway, since `/internal/**`
    is not routed through the gateway).
  - Ensure all tests pass; ask the user if questions arise.
  - _Requirements: 2.1, 3.10_ · _Validates design Property 1 (end-to-end)_

## Notes

- Tasks marked with `*` (task 7 and its sub-tasks) are optional/extended tests following the
  repo convention; they strengthen the design's testing strategy (unit slice + property-based
  + gateway isolation) and can be skipped for a minimal fix, but are recommended.
- Bugfix (explore-first) methodology: tasks 1-3 are written and run BEFORE the fix. Tasks 1-2
  MUST FAIL/pass-as-guard on the UNFIXED code (the `401` is the counterexample); do not change
  production code to satisfy them until task 4. Task 3 must PASS on the unfixed code (baseline).
- Re-use, don't rewrite: tasks 5 and 6 re-run the exact tests authored in tasks 1-3; they do
  not introduce new tests.
- Minimal blast radius: only `InternalEndpointSecurityConfig` (new) and `PaymentMirrorRestClient`
  (modified) change. `ResourceServerSecurityConfig`, `OpenAccountService`,
  `GlobalExceptionHandler`, and the gateway `application.yml` are UNCHANGED.
- Each task references the specific `bugfix.md` requirement sub-clauses and the design
  Correctness Properties it satisfies, for traceability.

## Task Dependency Graph

```json
{
  "waves": [
    { "id": 0, "tasks": ["1", "2", "3.1", "3.2", "3.3"] },
    { "id": 1, "tasks": ["4.1", "4.2"] },
    { "id": 2, "tasks": ["5", "6"] },
    { "id": 3, "tasks": ["7.1", "7.2", "7.3", "7.4"] },
    { "id": 4, "tasks": ["8"] }
  ]
}
```
