package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.AgentCatalog;
import dev.lakshya.analystdesk.agents.AgentResult;
import dev.lakshya.analystdesk.api.ResearchNote;
import dev.lakshya.analystdesk.agents.Task;
import dev.lakshya.analystdesk.coordinator.RunResult.TraceEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Component
public class ResearchDirector {

    private static final Logger log = LoggerFactory.getLogger(ResearchDirector.class);

    private final AgentCatalog agents;
    private final Planner planner;
    private final Router router;
    private final BudgetGuard budget;
    private final RunStore store;
    private final Clock clock;
    private final Dispatcher dispatcher;
    private final ConflictDetector conflicts;
    private final CritiqueLoop critique;

    public ResearchDirector(AgentCatalog agents, Planner planner, Router router, BudgetGuard budget, RunStore store, Clock clock,
                            Dispatcher dispatcher, ConflictDetector conflicts, CritiqueLoop critique) {
        this.agents = agents;
        this.planner = planner;
        this.router = router;
        this.budget = budget;
        this.store = store;
        this.clock = clock;
        this.dispatcher = dispatcher;
        this.conflicts = conflicts;
        this.critique = critique;
    }

    // LESSON: the coordinator loop. The Director decides; specialists only do.
    // - State: only the Director writes the Blackboard; a specialist gets a read-only text slice.
    // - Plan: the model plans ONCE. The Router may add steps for a NEEDS, but never re-plans, so one bad
    //   re-plan cannot send the whole run somewhere new.
    // - Stopping: the loop ends when no step can run, or when the budget trips. Never because a model "felt done".
    public RunResult run(String question) {
        String runId = UUID.randomUUID().toString();
        // Every line logged during this run (specialists' lines too) carries the run id.
        try (MDC.MDCCloseable ignored = MDC.putCloseable("runId", runId.substring(0, 8))) {
            return run(runId, question);
        }
    }

    private RunResult run(String runId, String question) {
        log.info("Run started (runId={}): {}", runId, question);
        long t0 = clock.millis();

        Plan plan;
        try {
            plan = planner.plan(question);
        } catch (RuntimeException e) {
            log.warn("Planning failed: {}", e.toString());
            return RunResult.failed(runId, question, "PLAN_FAILED: " + rootMessage(e), clock.millis() - t0);
        }
        Blackboard board = Blackboard.start(runId, question, plan, t0);
        List<TraceEntry> trace = new ArrayList<>();
        save(board);
        log.info("Plan accepted in {} ms: {} step(s)", clock.millis() - t0, plan.steps().size());
        for (PlanStep step : plan.steps()) {
            log.info("  {} {} after {}: {}", step.id(), step.agent(),
                    step.dependsOn().isEmpty() ? "nothing" : String.join(", ", step.dependsOn()), oneLine(step.instruction()));
        }

        String partialReason = null;
        while (true) {
            for (Blackboard.StepState blocked : router.blocked(board)) {
                String why = "a step it depends on did not finish";
                board.skip(blocked.step().id(), why);
                trace.add(new TraceEntry(blocked.step().id(), blocked.step().agent(), blocked.step().instruction(), "SKIPPED", why,
                        clock.millis() - t0, 0, 0));
                log.info("Step {} ({}) -> SKIPPED: {}", blocked.step().id(), blocked.step().agent(), why);
            }
            List<PlanStep> ready = router.readySteps(board);
            if (ready.isEmpty()) {
                break; // nothing left that can run
            }
            Optional<String> over = budget.exceeded(board);
            if (over.isPresent()) {
                partialReason = over.get();
                trace.add(new TraceEntry("-", "-", "-", "BUDGET", partialReason, clock.millis() - t0, 0, 0));
                log.warn("Stopping before step {}: {}", ready.get(0).id(), partialReason);
                break;
            }
            runBatch(board, ready.subList(0, Math.min(ready.size(), budget.remainingSteps(board))), trace);
        }

        // LESSON: producing and judging are separate stages. Nothing reaches the note without passing the critic.
        ResearchNote note = critique.review(board, trace);
        board.finish(partialReason == null ? Blackboard.Status.COMPLETE : Blackboard.Status.PARTIAL);
        save(board);
        board.conflicts().forEach(c -> log.warn("Conflict: {} {} {} has different values: {}", c.company(), c.metric(),
                c.period(), c.sides().stream().map(x -> x.value() + " (" + x.stepId() + ")").toList()));
        log.info("Run {}: {} step(s) run, {} claim(s), {} open need(s), {} unfinished, {} specialist tokens, {} ms",
                board.status(), board.stepsRun(), board.claims().size(), board.openNeeds().size(),
                board.unfinished().size(), board.tokensUsed(), clock.millis() - t0);
        return new RunResult(runId, partialReason == null ? RunResult.Status.COMPLETE : RunResult.Status.PARTIAL, question,
                partialReason, board.claims(), board.openNeeds(), board.conflicts(), board.steps(),
                board.unfinished().stream().map(s -> s.step().id()).toList(), trace,
                board.stepsRun(), board.tokensUsed(), clock.millis() - t0,
                board.verdicts(), board.bearClaims(), note);
    }

    // LESSON: fan out the ready steps, fan in on the one thread that owns the board. Each specialist's input is
    // built here, BEFORE dispatch, so no worker ever reads a board that is changing under it.
    private void runBatch(Blackboard board, List<PlanStep> batch, List<TraceEntry> trace) {
        List<Dispatcher.Job> jobs = new ArrayList<>();
        for (PlanStep step : batch) {
            String context = board.contextFor(step);
            Task task = new Task(step.id(), step.instruction(),
                    context.isBlank() ? Map.of() : Map.of("results of earlier steps", context));
            board.markRunning(step.id());
            jobs.add(new Dispatcher.Job(step, agents.find(step.agent()).orElse(null), task));
        }
        log.info("Dispatching {} step(s) together: {}", batch.size(), batch.stream().map(PlanStep::id).toList());
        for (MergeResult merged : dispatcher.dispatch(jobs)) {
            merge(board, merged, trace);
            board.recordConflicts(conflicts.find(board.claims()));
            save(board);
        }
    }

    private void merge(Blackboard board, MergeResult merged, List<TraceEntry> trace) {
        PlanStep step = merged.step();
        AgentResult result = merged.result();
        board.addUsage(result.usage());
        int tokens = result.usage() == null ? 0 : result.usage().tokens();
        String outcome;
        String detail;
        switch (result.status()) {
            case DONE -> {
                board.recordClaims(step.id(), step.agent(), result.claims());
                outcome = "DONE";
                detail = result.claims().size() + " claim(s)";
            }
            case NEEDS -> {
                // LESSON: keep what was found. A gap in one figure must not discard the rest.
                board.addClaims(step.id(), step.agent(), result.claims());
                Router.Handoff h = router.stepFor(result, step, board);
                if (h.step() != null) {
                    board.handOff(step.id(), h.step(), h.key());
                    outcome = "HANDOFF";
                    detail = "needs " + result.needsFrom() + ": " + result.needs() + " -> new step " + h.step().id();
                } else if (!result.claims().isEmpty()) {
                    board.partial(step.id(), step.agent(), result.needs(), h.refusal());
                    outcome = "PARTIAL";
                    detail = result.claims().size() + " claim(s); " + h.refusal();
                } else {
                    board.unresolved(step.id(), step.agent(), result.needs(), h.refusal());
                    outcome = "UNRESOLVED";
                    detail = h.refusal();
                }
            }
            default -> {
                board.fail(step.id(), result.error());
                outcome = "FAILED";
                detail = result.error().code() + ": " + result.error().message();
            }
        }
        String traced = merged.outcome() == MergeResult.Outcome.TIMED_OUT ? "TIMED_OUT" : outcome;
        trace.add(new TraceEntry(step.id(), step.agent(), step.instruction(), traced, detail,
                merged.startedAtMillis() - board.startedAtMillis(), merged.millis(), tokens));
        log.info("Step {} ({}) -> {} in {} ms, {} tokens: {}", step.id(), step.agent(), traced, merged.millis(), tokens, detail);
    }

    /** Saving is best effort: a database that is down must not lose the answer the user is waiting for. */
    private void save(Blackboard board) {
        try {
            store.save(board.snapshot());
        } catch (RuntimeException e) {
            log.warn("Could not save run {}: {}", board.runId(), e.toString());
        }
    }

    private static String oneLine(String text) {
        return text.replaceAll("\\s+", " ").strip();
    }

    private static String rootMessage(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        String m = String.valueOf(root.getMessage());
        return m.length() > 300 ? m.substring(0, 300) : m;
    }
}
