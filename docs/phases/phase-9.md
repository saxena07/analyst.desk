# Phase 9: The coordinator (hub-and-spoke)

**Lesson:** a coordinator owns the plan and the shared state, decides which specialist works next, routes every handoff, and decides when the job is done or the budget is spent. Specialists never talk to each other.

## What was built
`POST /research {"question": "..."}` now plans a question, runs the specialists one at a time, and returns the claims plus a trace. `GET /research/{runId}` returns the saved board from Postgres.

## Class guide (`dev.lakshya.analystdesk.coordinator`, plus two changes in `agents/`)
| Class | What it is for |
|---|---|
| `ResearchDirector` | The outer loop and the only writer of the board. Plans once, then repeats: skip blocked steps, pick the next ready step, check the budget, run the specialist, record the result, save. |
| `Planner` | One structured model call: question in, `Plan` out. Then checks the model cannot be trusted with: real agent names, unique ids, dependencies that point only backwards. Gives the model one chance to correct. |
| `Plan`, `PlanStep` | The plan: steps with an id, an agent, a self-contained instruction and `dependsOn`. A proposal of what should happen. |
| `Blackboard` | The state of one run: step statuses, claims, open needs, counters. Every method that changes it is package-private, so only the Director can write. Has `contextFor(step)`, the read-only text slice a specialist receives. |
| `Router` | Reads the board. `next()` gives the first ready step, `blocked()` the steps that can never run, and `stepFor()` turns a `NEEDS` into a new step or refuses it (no specialist named, itself, unknown, or the handoff limit). |
| `BudgetGuard` | Caps on steps, tokens and wall time, from `application.yml`. Checked before every step. |
| `RunStore`, `PostgresRunStore` | Saves the board as JSON in a `runs` table after every step. Created on first use. The interface lets tests use a fake. |
| `RunResult` | What the endpoint returns: status `COMPLETE`, `PARTIAL` or `FAILED`, claims, open needs, every step's final state, unfinished steps, trace, usage. |
| `CoordinatorConfig` | Builds the `BudgetGuard` and a `Clock` (a clock bean so tests can control time). |
| `agents/AgentCatalog` (new) | Interface for finding a specialist by name. `AgentRegistry` implements it; tests supply fakes. |
| `agents/AgentResult` (changed) | New `needsFrom`: which specialist can supply a need. |
| `api/ResearchController` | The two endpoints. |
| `CoordinatorTest` | 13 tests, no model or database. |

## The three design decisions, in code
- **Who owns state:** only the Director writes. Specialists get a text slice of the results of the steps they `dependsOn`, nothing more. A test checks that no writer method is public.
- **Plan vs state:** the model plans once. The Router can add steps for a `NEEDS` but never re-plans. `Plan` is what should happen, `Blackboard` is what did.
- **Stopping:** the loop ends when no step can run, or when the budget trips (`PARTIAL`, with `unfinished` listing the steps that never ran). A same-need handoff is allowed at most twice (`analyst.coordinator.max-handoffs`).

## Decisions you made
1. **`NEEDS(agent): ...` protocol.** A specialist now says who can help, in a typed `needsFrom`, so routing is deterministic code. The three prompts changed. A plain `NEEDS:` means nobody can help.
2. **Transcript step.** The planner includes transcript steps, they return `NEEDS` (no tool), and the run records them under `openNeeds` and carries on.
3. **Blackboard in Postgres** (`runs` table, one row per run, rewritten after every step).

## Deviations and judgement calls
- **`COMPLETE` does not mean "everything worked".** It means no step was left to run. A failed or unresolved step shows in `steps` and `openNeeds`; a step depending on it is `SKIPPED`.
- **A handed-off step counts as done only when the step it became is done,** so a step depending on it waits for the handoff.
- **Saving is best effort.** If Postgres is down the run still answers, with a warning in the log.
- **No final answer is written.** The result is claims and a trace; turning them into a note is the Writer's job (later).
- **Tokens count the specialists' loops only,** not the planning call or the formatting calls, so the real total is higher than `tokensUsed`.

## Check it
- `./mvnw test`: 67 tests pass, 1 skipped (14 new in `CoordinatorTest` + one new `SpecialistAgentTest`). They cover: order and the read-only slice; `NEEDS` becoming a new step; a dependent step waiting for a handoff; the handoff limit (5 agent calls, then a refused third handoff); an unsatisfiable need recorded as open; the step, token and time budgets each returning `PARTIAL` with the unfinished steps; skipping after a failed dependency; a throwing specialist; saving after every step; a failed plan returned as `FAILED`; plan validation; the single-writer rule.
- Live (Gemini, Postgres and Ollama running): "Compare the asset quality of HDFC Bank and ICICI Bank in FY24: gross NPA levels, what drove slippages, and how management described the outlook."
  - **Plan: 7 steps across all three specialists** (quant x3, filing x2, transcript x2). `COMPLETE`, 7 steps run, 52,643 tokens, 155 s.
  - Trace: s1 and s2 quant `DONE`; s3 filing `UNRESOLVED`; s4 filing `DONE` (10 claims); s5 and s6 transcript `UNRESOLVED` (no tool); s7 quant comparison `DONE`, depending on s1 and s2.
  - `GET /research/{runId}` returns the saved board; an unknown id is 404.
  - A second question (HDFC gross NPA change in percent) was routed to the Quant Analyst alone: 1 step, 5 s.

```bash
curl -s localhost:8080/research -H 'Content-Type: application/json' \
  -d '{"question":"Compare the asset quality of HDFC Bank and ICICI Bank in FY24: gross NPA levels, what drove slippages, and how management described the outlook."}'
```

## Problems the live run shows (not fixed in this phase)
- **The Quant figures are SAMPLE placeholders and read like facts.** The run says "HDFC Bank gross NPA FY24 is 3.0%" and "ICICI 2.0%" while the Filing Analyst's real ICICI figures from the annual report (page 142) are on a different basis and scale. The claims carry no SAMPLE label. Do not trust any quant number until `data/financials.csv` holds real, checked figures.
- **The HDFC commentary step failed.** s3 (HDFC drivers of slippages) came back as "nothing found in filings" after about 51 s and 27k tokens, and all 10 filing claims are about ICICI. The same topic worked in Phase 8 with a direct question, so this is retrieval and prompt sensitivity, not the coordinator.
- **The planner repeats itself and over-plans:** two transcript steps that can only fail. It also made every step independent except the last, so there is nothing yet to coordinate beyond one dependency (Phase 10 runs independent steps in parallel).
- **A real `NEEDS` handoff was not triggered live.** The planner routes numeric work to the Quant Analyst correctly, so a Filing Analyst `NEEDS(quant-analyst)` never occurred. The handoff is proven only with fake agents in the unit test; the real `NEEDS(agent)` parsing is tested in `SpecialistAgentTest`.
- Tool-reference citations still prove only that the tool was called (see Phase 8).

## Logging
The Director and Planner log the run start, planning attempts, the accepted plan, each step's start and outcome (time and tokens), and a run summary. Lines inside a run carry a short run id (`logging.pattern.level` in `application.yml`). Successful tool calls inside specialists are not logged.

## Also seen in a later live run (not fixed)
"Compare the gross NPA of HDFC Bank and ICICI Bank in FY24" returned `COMPLETE` without answering: the planner also asked for rupee amounts, both quant steps returned `NEEDS`, the Director records no claims from a `NEEDS` result, and the comparison step was skipped.

## Not done
- **Break it** (let specialists call each other through a "call agent" tool and compare traces): not run. Say if you want it.
- Learning-log answers are yours.
