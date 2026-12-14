# Phase 13: Memory and context management

**Lesson:** the context window is a budget: choose what each call sees, and compact, drop or retrieve the rest.

```
step -> ContextBuilder: instruction > earlier claims (compacted if needed) > procedure > saved notes -> specialist
inside the loop: old tool results become stubs once over the cap
```

## Read in this order
1. `memory/ContextBuilder.java`: priority order and budget.
2. `memory/Compactor.java`: what must survive (id, figure, citations).
3. `agents/ManualAgentLoop.clearOldResults`.
4. `memory/Notebook.java`, `memory/Procedures.java`, `ContextTest.java`.

## Design choices
- Token counts are estimates (4 characters per token).
- Compaction is done by code, not a model, so it cannot lose a citation.
- Recalled notes are marked as background, not citable; claims still need tool citations.
- Saved notes now persist in Postgres (`notes` table) instead of memory.
- Evidence is dropped from the board once its claim is accepted.
- Each trace entry has `contextTokens`; the log shows the size with and without budgeting.

## Check it
`./mvnw test`. Live: a note saved by one run was recalled by a related one (similarity 79 to 88%). Calls stayed near 4,000 tokens at most, under the 12,000 cap, so compaction and clearing did not trigger live; they are covered by tests only.

## Problems the live run showed
- The first version of the procedure file matched "NPA" and made agents ask for far more than the question needed. It was narrowed afterwards and not rerun live.
- The follow-up run escalated, so its note was never written.
- A note is recalled on similarity alone; a stale or wrong note would be offered too.

## Not done
- The guide's five-company comparison (only three banks are loaded), and **Break it**.
