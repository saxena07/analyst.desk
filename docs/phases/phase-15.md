# Phase 15: Evals

**Lesson:** test the system on a fixed set with measured outcomes, so a change can be compared with the last version.

```
evals/golden-set.json -> EvalRunner -> multi-agent or single-agent
                            -> AnswerScorer, TrajectoryScorer, FaithfulnessJudge -> evals/results/*.json + table
```

## Read in this order
1. `evals/golden-set.json`: 40 questions in six categories.
2. `evals/EvalRunner.java`, then the three scorers.
3. `agents/SingleAgentBaseline.java`.

## Run it
```bash
./mvnw spring-boot:run -Dspring-boot.run.arguments="--analyst.evals.run=true --analyst.evals.system=multi --analyst.memory.min-similarity=1.01"
# system=single for the baseline; add --analyst.evals.ids=lookup-1,trend-1 for a subset
```
Turning memory off stops earlier saved notes from leaking into an eval.

## First results (six questions, one per category, gemini)
| System | Accuracy | Avg tokens | Avg time |
|---|---|---|---|
| Multi-agent | 6/6 | 11,675 | 35 s |
| Single agent | 6/6 | 2,895 | 6 s |

Multi-agent tokens exclude planner, formatter, checker and writer calls, so its real cost is higher still.

The first faithfulness scores (single agent 60%) were wrong: the judge could not repeat `compareMetric` or `computeCagr` citations. After fixing it, the two affected questions scored 100% on both systems (files stamped 2311 and 2315).

## What this does and does not show
- Six easy questions cannot separate the systems. On them the single agent is far cheaper and just as accurate.
- One comparison question passed the trajectory check in one run and failed it in the next: that is run-to-run variation.
- Answer scoring only checks that expected numbers or keywords appear.

## Left for you
- Run the full set (hundreds of model calls; more than a free quota).
- Hand-label at least 10 claims and record how often you agree with the judge.
- Write two sentences on where each system wins.
- Change a prompt and compare the two result files.

## Not done
- **Break it** (vague judge; repeated runs) and the optional chart script.
