# Phase 12: Human-in-the-loop

**Lesson:** a long-running agent must pause, save its whole state, wait for a person and resume where it stopped; code, not the prompt, decides when a person is needed.

```
POST /research -> AWAITING_PLAN_APPROVAL --approve--> RUNNING --> (critic) --problem--> ESCALATED --answer--> RUNNING -> DONE
                          \--reject--> CANCELLED
DONE --save-note--> AWAITING_ACTION_APPROVAL --approve (writes)/reject--> DONE
```

## Read in this order
1. `coordinator/ResearchDirector.java`: `start`, `advance`, `oneUnit`, `approve`, `answer`.
2. `hitl/EscalationPolicy.java`: the rules that pause a run.
3. `coordinator/BoardState.java` and `Blackboard.export/restore`.
4. `HumanInTheLoopTest.java`.

## Design choices
- `POST /research` now returns a waiting run, not a finished answer.
- Each loop iteration restores the board from storage, does one unit of work and saves.
- State changes use a compare-and-set, so two approvals cannot both win.
- Time spent waiting for a person does not count against the time budget.
- `saveNote` is called in one place only, after approval.
- `run()` (autonomous, no pauses) stays for tests and evals.

## Check it
```bash
curl -s -X POST localhost:8080/research -H 'Content-Type: application/json' -d '{"question":"..."}'
curl -s -X POST localhost:8080/runs/{id}/approve
curl -s -X POST localhost:8080/runs/{id}/answer -H 'Content-Type: application/json' -d '{"acceptClaims":["c1"]}'
curl -s -X POST localhost:8080/runs/{id}/save-note   # then approve
```
Live: a run waited for approval, the app was restarted, approval completed it (1.12% and 1.24%); the note was saved only after a second approval; approving again returned 409. Escalation was tested with fake agents only.

## Limits
- Endpoints have no authentication yet (Phase 16).
- A run RUNNING when the app dies needs `POST /runs/{id}/resume`; a batch in progress is repeated.

## Not done
- **Break it** (escalation rule in the prompt instead of code) was not run.
