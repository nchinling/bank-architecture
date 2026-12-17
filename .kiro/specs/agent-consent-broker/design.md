# Design: Agent Consent Broker (ai-assistant-service)

## Overview
`ai-assistant-service` becomes the trusted broker between the browser and SAFR for
per-user consent. It derives user identity from the verified JWT, signs/looks-up/revokes
SAFR mandates on the user's behalf, bootstraps the agent registration + boundary policy
once, gates chat on consent, and routes guarded actions using the requesting user's own
mandate.

## New/changed components

### config/AiProperties.Safr - additions
- `agentId` (default e.g. "agent-ai-assistant"), `agentName`.
- `mandateExpiry` (Duration or Period, default P3M).
- `perTransactionLimit` (BigDecimal, default 500), `dailyLimit` (default 2000).
- Keep `baseUrl`, `agentCredential` (now optional - bootstrap can supply it), `validationTimeout`.
- `mandateRef`: DEPRECATED/removed from the request path (see SafrMandateClient).

### safr/SafrAdminClient (new @Component)
A RestClient to SAFR's admin surface (baseUrl = ai.safr.base-url). Methods:
- `Optional<AgentView> findAgent(String agentId)`           -> GET /admin/agents/{id}
- `IssuedAgent registerAgent(agentId, agentName)`           -> POST /admin/agents (returns credential)
- `void putBoundary(agentId, actions, perTx, daily)`        -> PUT /admin/agents/{id}/boundary
- `boolean hasActiveMandate(userId, agentId)`               -> GET /admin/mandates?userId=&agentId=
- `MandateView signMandate(userId, agentId, actions, subjects, expiresAt)` -> POST /admin/mandates
- `void revokeActive(userId, agentId)` or `revokeById(id)`  -> DELETE /admin/mandates/...
Never logs the credential or user token.

### safr/AgentIdentity (new, in-memory holder)
Holds the agent id + issued credential after bootstrap, for the process lifetime.

### bootstrap/AgentBootstrap (new @Component, runs on ApplicationReadyEvent)
1. findAgent(agentId). If absent -> registerAgent -> store credential in AgentIdentity.
   If present but we hold no credential (post-restart): per Req 1.3, register under a
   fresh unique agent id (agentId + "-" + short random) so we hold a usable credential;
   log a warning. (Simplest robust choice for the in-memory SAFR; documented.)
2. putBoundary(all six actions, perTx=500, daily=2000) - idempotent upsert.
3. On SAFR-unreachable: catch, log, set a "not bootstrapped" flag; retry lazily on first
   consent/chat use. Guarded actions fail closed until bootstrap completes.

### web/ConsentController (new @RestController, /ai/consent)
- `GET /ai/consent`    -> ConsentStatus{ consented, expiresAt? } via hasActiveMandate(sub, agentId).
- `POST /ai/consent`   -> ensure bootstrap; signMandate(sub, agentId, ALL_ACTIONS, {} subjects,
                          now+P3M); return { consented:true }. userId strictly from jwt.getSubject().
- `DELETE /ai/consent` -> revokeActive(sub, agentId); return 204/200.
All derive subject from @AuthenticationPrincipal Jwt. Never trust a body-supplied userId.

### ChatController / orchestrator - gate on consent (Req 5)
- Before running the tool loop / confirmation, the orchestrator (or a thin check in the
  controller) calls SafrAdminClient.hasActiveMandate(subject, agentId). If false, return a
  ChatResponse with type "consent_required" and a user-facing message; do NOT call the model
  for guarded actions. DECISION: implement the gate in the orchestrator.handle entry so both
  chat turns and confirmations are gated. The "consent_required" ChatResponse needs a new type
  value; add it to the response contract (ChatResponse already has a `type` string).

### Per-user mandate at validation (Req 6) - SafrProxyBankingApiClient change
- Today the proxy request carries no mandateRef (it already relies on SAFR). CONFIRM: the
  SafrProxyBankingApiClient builds the proxy request with userId = extractSubject(jwt) and NO
  mandateRef, so SAFR's pipeline resolves the active mandate via findActive(userId, agentId).
  This already matches Req 6.2. Action: REMOVE any remaining fixed mandateRef usage and the
  ai.safr.mandate-ref dependency; ensure userId is always the JWT sub. (The proxy client already
  decodes sub; keep that.)
- Net effect: once a user consents (their mandate exists), their guarded actions validate against
  THEIR mandate; before consent, findActive returns empty -> MANDATE_MISSING -> fail closed. The
  chat gate (Req 5) front-runs this so users get a friendly consent prompt rather than raw errors.

## Config (application.yml) additions
```
ai:
  safr:
    agent-id: ${AI_SAFR_AGENT_ID:agent-ai-assistant}
    agent-name: ${AI_SAFR_AGENT_NAME:RP Digital Bank AI Assistant}
    mandate-expiry: ${AI_SAFR_MANDATE_EXPIRY:P3M}
    per-transaction-limit: ${AI_SAFR_PER_TX_LIMIT:500}
    daily-limit: ${AI_SAFR_DAILY_LIMIT:2000}
```
Remove/ignore `ai.safr.mandate-ref`. `ai.safr.agent-credential` becomes optional (bootstrap fills it).

## Error handling & fail-closed
- SAFR unreachable during consent -> 503-style error to the UI; no mandate recorded.
- SAFR unreachable during chat -> consent check fails closed: treat as not-consented OR as
  unavailable; DECISION: if the consent check itself errors, return a "temporarily unavailable"
  chat response (do not silently allow). Guarded actions remain fail-closed via the proxy anyway.
- Never log secrets (agent credential, user JWT).

## Testing strategy
- Unit: SafrAdminClient response mapping (agent found/absent, mandate active/absent, sign, revoke).
- Unit/slice: ConsentController GET/POST/DELETE derive sub from JWT; body userId ignored.
- Orchestrator: chat gated when no mandate (type "consent_required"); proceeds when present.
- Bootstrap: registers when absent; idempotent boundary; lazy retry when SAFR down.
- Keep all existing tests green (update wiring/stubs as needed).