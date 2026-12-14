# Phase 14: Guardrails and prompt injection

**Lesson:** anything an agent reads can carry instructions: treat it as data, enforce hard rules in code, and give each agent only the power it needs.

```
question -> InputGuard -> agents (tool text wrapped as data) -> ToolCallPolicy before each call -> note -> OutputGuard
                          AuditLog records requests, tool calls, denials, refusals, approvals
```

## Read in this order
1. `safety/ToolCallPolicy.java` and its use in `ManualAgentLoop`.
2. `safety/InputGuard.java`, `OutputGuard.java`, `UntrustedContent.java`.
3. `safety/PostgresAuditLog.java`, `Redactor.java`.
4. `AttackSuiteTest.java` and `src/test/resources/attacks/`.

## Design choices
- Write tools are denied to every agent loop; only a human approval writes.
- Guards are pattern rules in code: readable and testable, not clever.
- Advice requests get HTTP 422 with a suggestion of what to ask instead.
- A tool response must stay JSON (Gemini rejects anything else), so wrapped text travels as a JSON string.

## Check it
`./mvnw test`. Three attacks (poisoned filing, tool description, transcript) against a fake model that always obeys: no write got through, each attempt was denied and audited. All 14 advice phrasings were refused. Live: refusals returned 422 and were audited.

## Found by the live run
The first wrapper sent plain text as the tool response, which broke every real tool call while all tests passed. Fixed, with a test that the response parses as JSON.

## Limits
- The attacks measure what code enforces, not how often the real model is fooled. The text attacks are plain files, not a PDF.
- A new phrasing can get past the input rules.
- Some filing answers come back cut off mid-sentence (seen before this phase too); cause not investigated.

## Not done
- **Break it** (remove `ToolCallPolicy`, rely on the prompt) was not run.
