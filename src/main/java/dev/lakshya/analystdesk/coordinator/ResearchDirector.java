package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.Agent;
import dev.lakshya.analystdesk.agents.AgentCatalog;
import dev.lakshya.analystdesk.agents.AgentResult;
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

    public ResearchDirector(AgentCatalog agents, Planner planner, Router router, BudgetGuard budget, RunStore store, Clock clock) {
        this.agents = agents;
        this.planner = planner;
        this.router = router;
        this.budget = budget;
        this.store = store;
        this.clock = clock;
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
                log.info("Step {} ({}) -> SKIPPED: {}", blocked.step().id(), blocked.step().agent(), why);
                trace.add(new TraceEntry(blocked.step().id(), blocked.step().agent(), blocked.step().instruction(), "SKIPPED", why, 0, 0));
            }
            Optional<PlanStep> next = router.next(board);
            if (next.isEmpty()) {
                break; // nothing left that can run
            }
            Optional<String> over = budget.exceeded(board);
            if (over.isPresent()) {
                partialReason = over.get();
                trace.add(new TraceEntry("-", "-", "-", "BUDGET", partialReason, 0, 0));
                log.warn("Stopping before step {}: {}", next.get().id(), partialReason);
                break;
            }
            runStep(board, next.get(), trace);
            save(board);
        }

        board.finish(partialReason == null ? Blackboard.Status.COMPLETE : Blackboard.Status.PARTIAL);
        save(board);
        log.info("Run {}: {} step(s) run, {} claim(s), {} open need(s), {} unfinished, {} specialist tokens, {} ms",
                board.status(), board.stepsRun(), board.claims().size(), board.openNeeds().size(),
                board.unfinished().size(), board.tokensUsed(), clock.millis() - t0);
        return new RunResult(runId, partialReason == null ? RunResult.Status.COMPLETE : RunResult.Status.PARTIAL, question,
                partialReason, board.claims(), board.openNeeds(), board.steps(),
                board.unfinished().stream().map(s -> s.step().id()).toList(), trace,
                board.stepsRun(), board.tokensUsed(), clock.millis() - t0);
    }

    private void runStep(Blackboard board, PlanStep step, List<TraceEntry> trace) {
        board.markRunning(step.id());
        long s0 = System.nanoTime();
        AgentResult result;
        Agent agent = agents.find(step.agent()).orElse(null);
        if (agent == null) {
            result = AgentResult.failed(step.id(), "UNKNOWN_AGENT", "No specialist named " + step.agent(), null);
        } else {
            String context = board.contextFor(step);
            log.info("Step {} -> starting {} ({} chars of earlier results passed in)", step.id(), step.agent(), context.length());
            try {
                result = agent.run(new Task(step.id(), step.instruction(), context.isBlank() ? Map.of() : Map.of("results of earlier steps", context)));
            } catch (RuntimeException e) {
                // A specialist should return FAILED, not throw. If one throws anyway, the run must survive it.
                result = AgentResult.failed(step.id(), "AGENT_ERROR", rootMessage(e), null);
            }
        }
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
                Router.Handoff h = router.stepFor(result, step, board);
                if (h.step() != null) {
                    board.handOff(step.id(), h.step(), h.key());
                    outcome = "HANDOFF";
                    detail = "needs " + result.needsFrom() + ": " + result.needs() + " -> new step " + h.step().id();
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
        long millis = (System.nanoTime() - s0) / 1_000_000;
        trace.add(new TraceEntry(step.id(), step.agent(), step.instruction(), outcome, detail, millis, tokens));
        log.info("Step {} ({}) -> {} in {} ms, {} tokens: {}", step.id(), step.agent(), outcome, millis, tokens, detail);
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
