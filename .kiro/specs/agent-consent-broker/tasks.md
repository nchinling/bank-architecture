# Tasks: Agent Consent Broker (ai-assistant-service)

- [ ] 1. Extend AiProperties.Safr (agentId, agentName, mandateExpiry=P3M, perTransactionLimit=500, dailyLimit=2000); add to application.yml; deprecate ai.safr.mandate-ref
  - _Requirements: 1, 6_

- [ ] 2. Create safr/SafrAdminClient (@Component) for SAFR admin surface
  - findAgent, registerAgent, putBoundary, hasActiveMandate, signMandate, revoke. Never log secrets.
  - _Requirements: 1, 2, 3, 4_
  - [ ]* 2.1 Unit tests for response mapping (found/absent/active/sign/revoke)

- [ ] 3. Create safr/AgentIdentity holder + bootstrap/AgentBootstrap (ApplicationReadyEvent)
  - Register agent if absent; store credential; idempotent boundary (all six, 500/2000); lazy retry if SAFR down.
  - _Requirements: 1_
  - [ ]* 3.1 Bootstrap tests (registers when absent; idempotent; lazy retry)

- [ ] 4. Create web/ConsentController (GET/POST/DELETE /ai/consent), subject strictly from JWT
  - _Requirements: 2, 3, 4_
  - [ ]* 4.1 Slice tests: subject from JWT; body userId ignored; status/opt-in/revoke

- [ ] 5. Gate chat on consent in the orchestrator (type "consent_required" when no mandate)
  - _Requirements: 5_
  - [ ]* 5.1 Orchestrator tests: gated when absent, proceeds when present

- [ ] 6. Make guarded actions use the per-user mandate (userId = JWT sub, no fixed mandateRef)
  - Ensure SafrProxyBankingApiClient sends userId=sub and no mandateRef; remove ai.safr.mandate-ref usage.
  - _Requirements: 6_

- [ ] 7. Thread the JWT subject to wherever the consent gate + proxy need it (controller already has sub)
  - _Requirements: 5, 6_

- [ ]* 8. End-to-end-ish tests with stubbed SAFR admin + proxy: no-consent -> consent_required; consent -> proceeds; revoke -> gated again
  - _Requirements: 3, 4, 5_

- [ ] 9. Build + all existing tests green; fail-closed preserved
  - _Requirements: 7_