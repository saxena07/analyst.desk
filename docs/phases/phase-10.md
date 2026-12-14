# Phase 10: Parallel dispatch and merging

**Lesson:** independent steps can run at the same time, but one thread must merge the results, cope with partial failure and notice claims that disagree.

```
plan -> ready steps -> Dispatcher (virtual threads, limit 3, timeout 90 s)
                          | s1 | s2 | s4 |
        Director thread <- results, in step order -> Blackboard -> ConflictDetector -> save
        repeat while steps are ready
```

## Read in this order
1. `coordinator/Dispatcher.java`: fan out, timeout, limit.
2. `coordinator/ResearchDirector.java`, `runBatch` and `merge`: inputs built before dispatch, one writer.
3. `coordinator/ConflictDetector.java`: same bank, metric, period and unit with different values.
4. `ParallelDispatchTest.java`.

## Design choices
- The executor is shut down with `shutdownNow()`, not try-with-resources: `close()` would wait for a stuck step.
- The timeout starts when a step starts, not while it waits for a permit.
- A permit is released at timeout, so an abandoned call that ignores the interrupt can briefly exceed the limit.
- Claims carry an optional `fact` (company, metric, period, value, unit), filled by the formatting call. Code drops it if the value is not written in the claim.
- Results are merged after the whole batch returns. A slow step delays the steps that depend on faster ones.
- Token and time budgets are checked between batches, so one batch can overshoot them. The step cap is exact.

## Also changed: the `NEEDS` fix
A specialist can return claims together with `NEEDS`. The claims are kept; if nobody can supply the rest, the step is `PARTIAL` and later steps still run, including when a handoff fails.

## Check it
`./mvnw test` (no key or Docker needed).

Live (one run, before the failed-handoff fix): the four independent steps were dispatched together, three starting at 2.4 s and the fourth when a permit freed at 6.0 s. 10 steps, 81 s, no conflicts (the values agreed).

## Problems the live run showed
- **Handoff ping-pong (fixed after the run, not rerun live):** the quant and filing analysts passed the missing rupee amount back and forth, rewording it each time, so the two-handoff limit was slow to catch it. The Router now refuses to hand a need back to an agent that already passed it on in that chain. The trade-off: a legitimate round trip is refused too.
- The repeated rounds also repeated the same claim.
- One filing step failed with uncited claims, one with a Gemini 429.
- The planner still asks for rupee amounts the question does not need.

## Not done
- **Break it** (workers writing to the board directly; concurrency 10) was not run.
