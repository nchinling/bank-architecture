# Requirements: Agent Consent Broker (ai-assistant-service)

## Introduction
The AI assistant must only act for a user who has explicitly consented (signed a SAFR
mandate). This spec makes `ai-assistant-service` the trusted consent broker: it
auto-registers the agent with SAFR once (bootstrap), exposes user-facing consent
endpoints (status / opt-in / revoke) that derive identity from the authenticated JWT,
gates the chat on consent, and uses each user's own mandate (not a single shared
`mandateRef`) when routing guarded actions through SAFR's proxy.

Scope of consent (fixed by product decision):
- Actions: all six guarded actions (getCustomerProfile, getAccounts, getAccount,
  getTransactions, categorizeSpending, transfer).
- Transfer: any destination; per-transaction limit 500 SGD; daily limit 2000 SGD
  (enforced via the agent's SAFR boundary policy).
- Mandate expiry: 3 months from consent.
- Revocable.

## Requirements

### Requirement 1: Agent auto-bootstrap with SAFR
**User story:** As an operator, I want the assistant to register itself with SAFR once
on startup, so there is no manual credential handling.

#### Acceptance Criteria
1. ON startup, THE Service SHALL check whether its configured agent id is registered with
   SAFR (`GET /admin/agents/{agentId}`).
2. IF not registered, THEN THE Service SHALL register it (`POST /admin/agents`) and retain
   the issued credential in memory for the process lifetime.
3. IF already registered AND the Service holds no credential (e.g. after a restart),
   THEN THE Service SHALL re-register under a fresh agent id OR surface a clear operator
   error, because SAFR returns a credential only once. DESIGN chooses the approach.
4. ON startup (idempotently), THE Service SHALL ensure the agent's SAFR boundary policy is
   set to: allowed actions = all six; per-transaction limit = 500; daily limit = 2000.
5. THE agent credential SHALL NEVER be logged or returned to any client.
6. IF SAFR is unreachable at startup, THE Service SHALL still start, retry bootstrap
   lazily on first use, and fail closed until bootstrap succeeds.

### Requirement 2: Consent status
**User story:** As the UI, I want to know whether the signed-in user has opted in.

#### Acceptance Criteria
1. WHEN `GET /ai/consent` is called with a valid JWT, THE Service SHALL return whether the
   user (JWT `sub`) has an active mandate for the agent, by calling SAFR's mandate lookup.
2. THE response SHALL include at least `{ consented: boolean }` and MAY include expiry.
3. IF the JWT is missing/invalid, THE Service SHALL return 401 (handled by the existing
   resource-server config).

### Requirement 3: Grant consent (opt-in)
**User story:** As a user, when I agree to the T&C, I want the assistant authorized for me.

#### Acceptance Criteria
1. WHEN `POST /ai/consent` is called with a valid JWT, THE Service SHALL sign a SAFR mandate
   for `userId = JWT sub` and the configured agent, scope = all six actions, subjects = any
   (unrestricted), expiry = now + 3 months.
2. THE Service SHALL derive `userId` ONLY from the verified JWT `sub`, never from the request
   body (so a user cannot consent on another user's behalf).
3. WHEN consent already exists, re-posting SHALL be idempotent (re-sign supersedes; still active).
4. ON success THE Service SHALL return `{ consented: true }` (HTTP 200/201).
5. IF SAFR rejects the signing (e.g. agent unknown), THE Service SHALL surface a clear error
   and remain fail-closed (no consent recorded).

### Requirement 4: Revoke consent
#### Acceptance Criteria
1. WHEN `DELETE /ai/consent` is called with a valid JWT, THE Service SHALL revoke the user's
   active mandate for the agent via SAFR's revoke endpoint.
2. Revoke SHALL be idempotent (revoking when none exists returns success).
3. AFTER revoke, `GET /ai/consent` SHALL report `consented: false`, and chat SHALL be gated.

### Requirement 5: Gate the chat on consent
**User story:** As the bank, I want the assistant to refuse to act until the user consents.

#### Acceptance Criteria
1. WHEN `POST /ai/chat` is called by a user with NO active mandate, THE Service SHALL NOT
   perform any guarded action and SHALL return a response indicating consent is required
   (a machine-readable signal the UI can detect, e.g. `type: "consent_required"`), with HTTP 200.
2. WHEN the user HAS an active mandate, chat SHALL proceed as today.
3. The consent check SHALL use the user's JWT `sub`.

### Requirement 6: Per-user mandate at validation time
**User story:** As SAFR, I want each user's own mandate used, not one shared reference.

#### Acceptance Criteria
1. WHEN the agent routes a guarded action through SAFR's proxy, THE Service SHALL cause SAFR
   to evaluate against the REQUESTING USER'S mandate (userId = JWT sub).
2. THE Service SHALL STOP sending a single fixed `AI_SAFR_MANDATE_REF`; instead it SHALL let
   SAFR resolve the active mandate by `(userId, agentId)` (send no/empty mandateRef so SAFR's
   `findActive` path is used), OR look up and send the user's own mandate id.
3. The fixed `ai.safr.mandate-ref` config MAY be removed or left ignored; design decides.

### Requirement 7: Security and backward-compat
#### Acceptance Criteria
1. The browser SHALL NOT be able to call SAFR's admin endpoints directly; only this Service does.
2. The agent credential and user JWT SHALL never be logged.
3. Existing guarded-action behavior (fail-closed on reject/unavailable) SHALL be preserved.
4. All existing ai-assistant-service tests SHALL remain green.