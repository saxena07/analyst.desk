package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.AgentCatalog;
import dev.lakshya.analystdesk.agents.AgentResult;
import dev.lakshya.analystdesk.api.ResearchNote;
import dev.lakshya.analystdesk.agents.Task;
import dev.lakshya.analystdesk.coordinator.RunResult.TraceEntry;
import dev.lakshya.analystdesk.hitl.EscalationPolicy;
import dev.lakshya.analystdesk.hitl.HumanRequest;
import dev.lakshya.analystdesk.hitl.Run;
import dev.lakshya.analystdesk.hitl.RunRepository;
import dev.lakshya.analystdesk.hitl.RunState;
import dev.lakshya.analystdesk.llm.StructuredOutputFailed;
import dev.lakshya.analystdesk.memory.ContextBuilder;
import dev.lakshya.analystdesk.safety.AdviceRefused;
import dev.lakshya.analystdesk.safety.AuditLog;
import dev.lakshya.analystdesk.safety.InputGuard;
import dev.lakshya.analystdesk.safety.OutputGuard;
import dev.lakshya.analystdesk.safety.Redactor;
import org.springframework.beans.factory.annotation.Autowired;
import dev.lakshya.analystdesk.tools.NotebookTools;
import dev.lakshya.analystdesk.tools.ToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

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
    private final RunRepository runs;
    private final EscalationPolicy policy;
    private final NotebookTools notebook;
    private final ContextBuilder contexts;
    private final Set<String> active = ConcurrentHashMap.newKeySet();

    // Defaults mean the guards are on even where nothing wires them; Spring replaces the audit log with Postgres.
    private InputGuard inputGuard = new InputGuard();
    private OutputGuard outputGuard = new OutputGuard();
    private AuditLog audit = AuditLog.NONE;

    @Autowired
    void setSafety(InputGuard inputGuard, OutputGuard outputGuard, AuditLog audit) {
        this.inputGuard = inputGuard;
        this.outputGuard = outputGuard;
        this.audit = audit;
    }

    public ResearchDirector(AgentCatalog agents, Planner planner, Router router, BudgetGuard budget, RunStore store, Clock clock,
                            Dispatcher dispatcher, ConflictDetector conflicts, CritiqueLoop critique,
                            RunRepository runs, EscalationPolicy policy, NotebookTools notebook, ContextBuilder contexts) {
        this.agents = agents;
        this.planner = planner;
        this.router = router;
        this.budget = budget;
        this.store = store;
        this.clock = clock;
        this.dispatcher = dispatcher;
        this.conflicts = conflicts;
        this.critique = critique;
        this.runs = runs;
        this.policy = policy;
        this.notebook = notebook;
        this.contexts = contexts;
    }

    /** Plans, saves, and stops for approval. Autonomous runs (tests, evals) go straight to RUNNING. */
    public Run start(String question, boolean autonomous) {
        String runId = UUID.randomUUID().toString();
        try (MDC.MDCCloseable ignored = logContext(runId)) {
            log.info("Run started (runId={}): {}", runId, Redactor.redact(question));
            audit.record("request", "user", question);
            if (inputGuard.asksForAdvice(question)) {
                audit.record("refusal", "input-guard", question);
                throw new AdviceRefused();
            }
            long t0 = clock.millis();
            Plan plan = planner.plan(question);
            Blackboard board = Blackboard.start(runId, question, plan, t0);
            log.info("Plan accepted in {} ms: {} step(s)", clock.millis() - t0, plan.steps().size());
            for (PlanStep step : plan.steps()) {
                log.info("  {} {} after {}: {}", step.id(), step.agent(),
                        step.dependsOn().isEmpty() ? "nothing" : String.join(", ", step.dependsOn()), oneLine(step.instruction()));
            }
            Run run = new Run(runId, question, autonomous ? RunState.RUNNING : RunState.AWAITING_PLAN_APPROVAL, autonomous,
                    plan, board.export(clock.millis()), List.of(), autonomous ? null : policy.approvePlan(plan),
                    false, false, null, null);
            runs.save(run);
            save(board);
            return run;
        }
    }

    /** Start to finish with no pauses. Used by tests and evals. */
    public RunResult run(String question) {
        long t0 = clock.millis();
        try {
            Run run = start(question, true);
            return result(advance(run.runId()), clock.millis() - t0);
        } catch (AdviceRefused e) {
            return RunResult.failed(UUID.randomUUID().toString(), question, "REFUSED: " + e.getMessage(), clock.millis() - t0);
        } catch (PlanInvalid | StructuredOutputFailed e) {
            log.warn("Planning failed: {}", e.toString());
            return RunResult.failed(UUID.randomUUID().toString(), question, "PLAN_FAILED: " + rootMessage(e), clock.millis() - t0);
        }
    }

    // LESSON: the run can stop at any iteration, so every iteration starts by loading state and ends by saving it.
    // - State: only the Director writes the Blackboard; a specialist gets a read-only text slice.
    // - Plan: the model plans ONCE. The Router may add steps for a NEEDS, but never re-plans.
    // - Stopping: no step can run, the budget trips, or a person is needed. Never because a model "felt done".
    public Run advance(String runId) {
        // One thread per run: a second caller gets the current state back instead of running it twice.
        if (!active.add(runId)) {
            return require(runId);
        }
        try (MDC.MDCCloseable ignored = logContext(runId)) {
            Run run = require(runId);
            while (run.state() == RunState.RUNNING) {
                run = oneUnit(run);
                runs.save(run);
            }
            return run;
        } finally {
            active.remove(runId);
        }
    }

    /** One batch of steps, or the critic stage, or the writing stage. */
    private Run oneUnit(Run run) {
        Blackboard board = Blackboard.restore(run.runId(), run.question(), run.board(), clock.millis());
        List<TraceEntry> trace = new ArrayList<>(run.trace());
        if (!run.reviewed()) {
            String reason = run.reason();
            for (Blackboard.StepState blocked : router.blocked(board)) {
                String why = "a step it depends on did not finish";
                board.skip(blocked.step().id(), why);
                trace.add(new TraceEntry(blocked.step().id(), blocked.step().agent(), blocked.step().instruction(), "SKIPPED", why,
                        clock.millis() - board.startedAtMillis(), 0, 0));
                log.info("Step {} ({}) -> SKIPPED: {}", blocked.step().id(), blocked.step().agent(), why);
            }
            List<PlanStep> ready = router.readySteps(board);
            Optional<String> over = ready.isEmpty() ? Optional.empty() : budget.exceeded(board);
            if (!ready.isEmpty() && over.isEmpty()) {
                runBatch(board, ready.subList(0, Math.min(ready.size(), budget.remainingSteps(board))), trace);
                save(board);
                return run.progress(board.export(clock.millis()), trace, false, reason);
            }
            if (over.isPresent()) {
                reason = over.get();
                trace.add(new TraceEntry("-", "-", "-", "BUDGET", reason, clock.millis() - board.startedAtMillis(), 0, 0));
                log.warn("Stopping before step {}: {}", ready.get(0).id(), reason);
            }
            // LESSON: producing and judging are separate stages. Nothing reaches the note without passing the critic.
            critique.review(board, trace);
            board.clearAcceptedEvidence();
            save(board);
            Run reviewed = run.progress(board.export(clock.millis()), trace, true, reason);
            Optional<HumanRequest> ask = run.autonomous() || run.answered() ? Optional.empty() : policy.check(board);
            return ask.map(request -> {
                log.info("Escalating: {}", request.question());
                return reviewed.with(RunState.ESCALATED, request);
            }).orElse(reviewed);
        }
        ResearchNote note = critique.write(board, trace);
        List<String> violations = note == null ? List.of() : outputGuard.violations(note);
        if (!violations.isEmpty()) {
            log.warn("Note blocked by the output guard: {}", violations);
            audit.record("output_blocked", "output-guard", String.join(" | ", violations));
            trace.add(new TraceEntry("-", "output-guard", "-", "BLOCKED", String.join(" | ", violations),
                    clock.millis() - board.startedAtMillis(), 0, 0));
            note = null;
        }
        board.finish(run.reason() == null ? Blackboard.Status.COMPLETE : Blackboard.Status.PARTIAL);
        save(board);
        board.conflicts().forEach(c -> log.warn("Conflict: {} {} {} has different values: {}", c.company(), c.metric(),
                c.period(), c.sides().stream().map(x -> x.value() + " (" + x.stepId() + ")").toList()));
        log.info("Run {}: {} step(s) run, {} claim(s), {} open need(s), {} unfinished, {} specialist tokens",
                board.status(), board.stepsRun(), board.claims().size(), board.openNeeds().size(),
                board.unfinished().size(), board.tokensUsed());
        return run.progress(board.export(clock.millis()), trace, true, run.reason()).withNote(note).with(RunState.DONE, null);
    }

    /** A person's approval of the plan or of a write action. */
    public Run approve(String runId) {
        Run run = require(runId);
        if (run.state() == RunState.AWAITING_PLAN_APPROVAL) {
            claim(runId, RunState.AWAITING_PLAN_APPROVAL, RunState.RUNNING);
            audit.record("approval", "user", "plan of run " + runId);
            runs.save(run.with(RunState.RUNNING, null));
            return advance(runId);
        }
        if (run.state() == RunState.AWAITING_ACTION_APPROVAL) {
            claim(runId, RunState.AWAITING_ACTION_APPROVAL, RunState.DONE);
            // LESSON: the write happens here and nowhere else, after a person said yes.
            audit.record("approval", "user", "save the note of run " + runId);
            ToolResult saved = notebook.saveNote("run-" + runId, run.question(), text(run.note()));
            Run done = run.with(RunState.DONE, null);
            runs.save(done);
            if (!saved.ok()) {
                throw new IllegalStateException("The note was not saved: " + saved.error().message());
            }
            log.info("Note run-{} saved after approval", runId);
            return done;
        }
        throw new WrongState(runId, run.state(), "approve");
    }

    public Run reject(String runId) {
        Run run = require(runId);
        RunState to = switch (run.state()) {
            case AWAITING_PLAN_APPROVAL, ESCALATED -> RunState.CANCELLED;
            case AWAITING_ACTION_APPROVAL -> RunState.DONE; // the research stands; only the write is refused
            default -> throw new WrongState(runId, run.state(), "reject");
        };
        claim(runId, run.state(), to);
        audit.record("rejection", "user", "run " + runId + " while " + run.state());
        Run next = run.with(to, null);
        runs.save(next);
        return next;
    }

    /** A person's decision on an escalation: the listed claims are accepted, the rest stay out. */
    public Run answer(String runId, List<String> acceptClaims) {
        Run run = require(runId);
        if (run.state() != RunState.ESCALATED) {
            throw new WrongState(runId, run.state(), "answer");
        }
        Blackboard board = Blackboard.restore(run.runId(), run.question(), run.board(), clock.millis());
        List<String> unknown = acceptClaims.stream().filter(id -> board.claims().stream().noneMatch(c -> c.id().equals(id))).toList();
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("No such claim: " + unknown);
        }
        claim(runId, RunState.ESCALATED, RunState.RUNNING);
        audit.record("approval", "user", "run " + runId + " accept claims " + acceptClaims);
        board.addVerdicts(acceptClaims.stream()
                .map(id -> new Verdict(id, Verdict.Outcome.ACCEPTED, "Accepted by a person.")).toList());
        List<TraceEntry> trace = new ArrayList<>(run.trace());
        trace.add(new TraceEntry("-", "human", "-", "ANSWERED", "accepted " + acceptClaims,
                clock.millis() - board.startedAtMillis(), 0, 0));
        runs.save(run.progress(board.export(clock.millis()), trace, true, run.reason()).markAnswered().with(RunState.RUNNING, null));
        return advance(runId);
    }

    /** Asks to write the finished note to the notebook. Nothing is written until approve(). */
    public Run requestSave(String runId) {
        Run run = require(runId);
        if (run.state() != RunState.DONE || run.note() == null) {
            throw new WrongState(runId, run.state(), "save a note from");
        }
        HumanRequest request = new HumanRequest(HumanRequest.Type.CONFIRM_ACTION, "Save this note to the notebook as run-" + runId + "?",
                List.of(text(run.note())), List.of("approve", "reject"));
        claim(runId, RunState.DONE, RunState.AWAITING_ACTION_APPROVAL);
        Run waiting = run.with(RunState.AWAITING_ACTION_APPROVAL, request);
        runs.save(waiting);
        return waiting;
    }

    public Run require(String runId) {
        return runs.find(runId).orElseThrow(() -> new NoSuchRun(runId));
    }

    public RunResult result(Run run, long millis) {
        Blackboard board = Blackboard.restore(run.runId(), run.question(), run.board(), clock.millis());
        RunResult.Status status = run.reason() == null ? RunResult.Status.COMPLETE : RunResult.Status.PARTIAL;
        return new RunResult(run.runId(), status, run.question(), run.reason(), board.claims(), board.openNeeds(),
                board.conflicts(), board.steps(), board.unfinished().stream().map(x -> x.step().id()).toList(), run.trace(),
                board.stepsRun(), board.tokensUsed(), millis, board.verdicts(), board.bearClaims(), run.note());
    }

    private void claim(String runId, RunState from, RunState to) {
        if (!runs.transition(runId, from, to)) {
            throw new WrongState(runId, require(runId).state(), "move on");
        }
    }

    private static MDC.MDCCloseable logContext(String runId) {
        // Every line logged during this run (specialists' lines too) carries the run id.
        return MDC.putCloseable("runId", runId.substring(0, Math.min(8, runId.length())));
    }

    private static String text(ResearchNote note) {
        StringBuilder sb = new StringBuilder(note.summary()).append("\n");
        note.findings().forEach(f -> sb.append("\n- ").append(f.claim()).append(" (").append(f.evidence()).append(')'));
        if (!note.bearCase().isEmpty()) {
            sb.append("\n\nBear case:");
            note.bearCase().forEach(f -> sb.append("\n- ").append(f.claim()).append(" (").append(f.evidence()).append(')'));
        }
        return sb.toString();
    }

    // LESSON: fan out the ready steps, fan in on the one thread that owns the board. Each specialist's input is
    // built here, BEFORE dispatch, so no worker ever reads a board that is changing under it.
    private void runBatch(Blackboard board, List<PlanStep> batch, List<TraceEntry> trace) {
        List<Dispatcher.Job> jobs = new ArrayList<>();
        Map<String, Integer> contextTokens = new HashMap<>();
        for (PlanStep step : batch) {
            ContextBuilder.Context context = contexts.build(step, board);
            contextTokens.put(step.id(), context.tokens());
            log.info("Step {} context: {} tokens ({} without budgeting){}{}", step.id(), context.tokens(), context.fullTokens(),
                    context.compacted() ? ", compacted" : "", context.dropped().isEmpty() ? "" : ", dropped " + context.dropped());
            context.notes().forEach(n -> trace.add(new TraceEntry("-", "memory", "-", "RECALLED",
                    step.id() + " was given saved note " + n.noteId() + " (similarity " + Math.round(n.similarity() * 100) + "%)",
                    clock.millis() - board.startedAtMillis(), 0, 0)));
            Task task = new Task(step.id(), step.instruction(), context.inputs());
            board.markRunning(step.id());
            jobs.add(new Dispatcher.Job(step, agents.find(step.agent()).orElse(null), task));
        }
        log.info("Dispatching {} step(s) together: {}", batch.size(), batch.stream().map(PlanStep::id).toList());
        for (MergeResult merged : dispatcher.dispatch(jobs)) {
            merge(board, merged, trace, contextTokens.getOrDefault(merged.step().id(), 0));
            board.recordConflicts(conflicts.find(board.claims()));
            save(board);
        }
    }

    private void merge(Blackboard board, MergeResult merged, List<TraceEntry> trace, int contextTokens) {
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
                merged.startedAtMillis() - board.startedAtMillis(), merged.millis(), tokens, contextTokens));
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
