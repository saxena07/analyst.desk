# Phase 11: The critic loop (evaluator-optimizer)

**Lesson:** a separate evaluator checks the work against explicit criteria and sends specific feedback back to be fixed, in a bounded loop. Generating and judging are different jobs.

```
claims -> Fact-Checker --rejected--> same specialist (with the reason) --> Fact-Checker   (max 2 rounds)
             |accepted
             v
       Bear-Case Agent -> Fact-Checker (once) -> settle conflicts -> Writer -> ResearchNote
```

## Read in this order
1. `coordinator/CritiqueLoop.java`: the loop, its hard stop and the revision step.
2. `agents/FactChecker.java`: code checks tool figures; one model call judges the rest.
3. `agents/Writer.java`: code builds findings and checks the summary.
4. `CritiqueLoopTest.java`.

## Design choices
- Each claim keeps what the tool returned (`evidence`), so the checker has something to check against.
- The checker sees claim and evidence only, never the producer's reasoning.
- A figure from a financial tool is compared in code. No model call.
- Only accepted claims reach the Writer. A summary sentence is dropped if it cites no accepted claim or has a number its claims do not.
- A conflict where both sides pass is `UNRESOLVED`: neither is a finding, and the summary says so.
- The bear-case agent is not in the planner's list of specialists.
- If the checker call fails, nothing unchecked is accepted.

## Limits
- Specialists still pass unchecked claims to the steps that depend on them; checking happens after all steps.
- A revision cannot hand off with `NEEDS`.
- Tokens count specialists and the bear case, not the planner, formatter, checker or writer.
- Two rounds means one revision.

## Check it
`./mvnw test` (no key or Docker needed).

Live (one question, "What was HDFC Bank gross NPA percentage in FY24?"): 21 s. The claim and four counter-claims were accepted and the note was written. Nothing was rejected, so the revision round is proven only with fake agents.

## Problems the live run showed
- The bear case is weak: its first point repeats the finding, and it returned four points although the prompt says at most three.

## Not done
- **Break it** (self-checking agent; very high `maxRounds`) was not run.
