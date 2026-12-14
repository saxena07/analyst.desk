package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.AgentCatalog;
import dev.lakshya.analystdesk.agents.AgentResult;
import dev.lakshya.analystdesk.agents.AgentResult.Claim;
import dev.lakshya.analystdesk.agents.BearCaseAgent;
import dev.lakshya.analystdesk.agents.FactChecker;
import dev.lakshya.analystdesk.agents.Task;
import dev.lakshya.analystdesk.agents.Writer;
import dev.lakshya.analystdesk.api.ResearchNote;
import dev.lakshya.analystdesk.coordinator.Blackboard.ClaimEntry;
import dev.lakshya.analystdesk.coordinator.RunResult.TraceEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Check, revise, check again, then challenge and write. Runs on the Director's thread: still one writer. */
@Component
public class CritiqueLoop {

    private static final Logger log = LoggerFactory.getLogger(CritiqueLoop.class);

    private final AgentCatalog agents;
    private final Dispatcher dispatcher;
    private final BudgetGuard budget;
    private final ConflictDetector conflicts;
    private final FactChecker factChecker;
    private final BearCaseAgent bearCase;
    private final Writer writer;
    private final Clock clock;
    private final int maxRounds;

    public CritiqueLoop(AgentCatalog agents, Dispatcher dispatcher, BudgetGuard budget, ConflictDetector conflicts,
                        FactChecker factChecker, BearCaseAgent bearCase, Writer writer, Clock clock,
                        @Value("${analyst.critique.max-rounds}") int maxRounds) {
        this.agents = agents;
        this.dispatcher = dispatcher;
        this.budget = budget;
        this.conflicts = conflicts;
        this.factChecker = factChecker;
        this.bearCase = bearCase;
        this.writer = writer;
        this.clock = clock;
        this.maxRounds = maxRounds;
    }

    /** Judges everything on the board. Writing comes separately, so a person can step in between. */
    public void review(Blackboard board, List<TraceEntry> trace) {
        if (board.claims().isEmpty()) {
            return;
        }
        // LESSON: the loop has a hard stop. A claim that cannot be fixed must not be retried for ever.
        for (int round = 1; round <= maxRounds; round++) {
            List<Verdict> rejected = check(board, trace, round).stream().filter(Verdict::isRejected).toList();
            if (rejected.isEmpty() || round == maxRounds) {
                break;
            }
            if (!revise(board, rejected, trace)) {
                break;
            }
        }
        challenge(board, trace);
        resolveConflicts(board, trace);
    }

    /** Returns the note built from accepted claims, or null if none survived. */
    public ResearchNote write(Blackboard board, List<TraceEntry> trace) {
        if (board.claims().isEmpty()) {
            return null;
        }
        List<String> disputed = conflicts.find(board.claims()).stream()
                .filter(c -> c.sides().stream().anyMatch(s -> board.verdicts().containsKey(s.claimId())
                        && board.verdicts().get(s.claimId()).outcome() == Verdict.Outcome.UNRESOLVED
                        && !board.isAccepted(s.claimId())))
                .map(c -> c.company() + " " + c.metric() + " " + c.period() + " reported as "
                        + c.sides().stream().map(ConflictDetector.Side::value).distinct().toList())
                .toList();
        Map<String, Claim> accepted = new LinkedHashMap<>();
        board.claims().stream().filter(c -> board.isAccepted(c.id())).forEach(c -> accepted.put(c.id(), c.claim()));
        if (accepted.isEmpty()) {
            note(board, trace, "writer", "SKIPPED", "no claim was accepted, so there is no note");
            return null;
        }
        List<Claim> bear = board.bearClaims().stream().filter(c -> board.isAccepted(c.id())).map(ClaimEntry::claim).toList();
        ResearchNote note = writer.write(board.question(), accepted, bear, disputed);
        note(board, trace, "writer", "WRITTEN", accepted.size() + " finding(s), " + bear.size() + " bear point(s)");
        return note;
    }

    private List<Verdict> check(Blackboard board, List<TraceEntry> trace, int round) {
        Map<String, Claim> pending = new LinkedHashMap<>();
        board.pendingClaims().forEach(c -> pending.put(c.id(), c.claim()));
        if (pending.isEmpty()) {
            return List.of();
        }
        List<Verdict> verdicts;
        try {
            verdicts = factChecker.check(pending);
        } catch (RuntimeException e) {
            // Nothing unchecked is ever accepted. Asking the authors to revise would not help, so no retry.
            log.warn("Fact check failed: {}", e.toString());
            board.addVerdicts(pending.keySet().stream()
                    .map(id -> new Verdict(id, Verdict.Outcome.UNSUPPORTED, "Not checked: the fact-checker failed.")).toList());
            note(board, trace, "fact-checker", "FAILED", "round " + round + ": " + e.getMessage());
            return List.of();
        }
        board.addVerdicts(verdicts);
        long accepted = verdicts.stream().filter(v -> v.outcome() == Verdict.Outcome.ACCEPTED).count();
        note(board, trace, "fact-checker", "CHECKED", "round " + round + ": " + accepted + " accepted, "
                + (verdicts.size() - accepted) + " not");
        verdicts.stream().filter(Verdict::isRejected)
                .forEach(v -> note(board, trace, "fact-checker", v.outcome().name(), v.claimId() + ": " + v.reason()));
        return verdicts;
    }

    // LESSON: the critique goes back to the SAME specialist with the claim and the reason, so it can act on it.
    private boolean revise(Blackboard board, List<Verdict> rejected, List<TraceEntry> trace) {
        Map<String, List<String>> feedback = new LinkedHashMap<>();
        for (Verdict v : rejected) {
            board.claims().stream().filter(c -> c.id().equals(v.claimId())).findFirst().ifPresent(c ->
                    feedback.computeIfAbsent(c.stepId(), k -> new ArrayList<>())
                            .add("- \"" + c.claim().text() + "\" was rejected: " + v.reason()));
        }
        if (feedback.isEmpty() || budget.exceeded(board).isPresent()) {
            return false;
        }
        List<Dispatcher.Job> jobs = new ArrayList<>();
        Map<String, String> revised = new LinkedHashMap<>(); // revision step -> the step it corrects
        for (Map.Entry<String, List<String>> entry : feedback.entrySet()) {
            if (jobs.size() >= budget.remainingSteps(board)) {
                break;
            }
            PlanStep original = board.step(entry.getKey()).orElseThrow().step();
            String instruction = original.instruction() + "\nA checker rejected some of your claims. Check again with your "
                    + "tools and give corrected claims only:\n" + String.join("\n", entry.getValue());
            PlanStep fix = new PlanStep("s" + (board.steps().size() + 1), original.agent(), instruction, List.of());
            board.addStep(fix, "revision of " + original.id());
            board.markRunning(fix.id());
            revised.put(fix.id(), original.id());
            jobs.add(new Dispatcher.Job(fix, agents.find(fix.agent()).orElse(null), new Task(fix.id(), instruction, Map.of())));
        }
        for (MergeResult merged : dispatcher.dispatch(jobs)) {
            String originalId = revised.get(merged.step().id());
            AgentResult result = merged.result();
            PlanStep step = merged.step();
            board.addUsage(result.usage());
            String outcome;
            if (!result.claims().isEmpty()) {
                board.recordClaims(step.id(), step.agent(), result.claims());
                board.claims().stream().filter(c -> c.stepId().equals(originalId) && !board.isAccepted(c.id()))
                        .forEach(c -> board.supersede(c.id()));
                outcome = "REVISED";
            } else if (result.status() == AgentResult.Status.NEEDS) {
                board.unresolved(step.id(), step.agent(), result.needs(), "no corrected claim");
                outcome = "UNRESOLVED";
            } else {
                board.fail(step.id(), result.error());
                outcome = "FAILED";
            }
            trace.add(new TraceEntry(step.id(), step.agent(), step.instruction(), outcome, result.claims().size() + " claim(s)",
                    merged.startedAtMillis() - board.startedAtMillis(), merged.millis(),
                    result.usage() == null ? 0 : result.usage().tokens()));
            log.info("Revision {} ({}) -> {}", step.id(), step.agent(), outcome);
        }
        return true;
    }

    private void challenge(Blackboard board, List<TraceEntry> trace) {
        if (budget.exceeded(board).isPresent()) {
            note(board, trace, "bear-case-agent", "SKIPPED", "budget spent");
            return;
        }
        StringBuilder findings = new StringBuilder();
        board.claims().stream().filter(c -> board.isAccepted(c.id()))
                .forEach(c -> findings.append("- ").append(c.claim().text()).append('\n'));
        try {
            AgentResult result = bearCase.challenge(board.question(), findings.toString());
            board.addUsage(result.usage());
            board.addBearClaims(result.claims());
            note(board, trace, "bear-case-agent", result.status().name(), result.claims().size() + " counter-claim(s)");
            if (!result.claims().isEmpty()) {
                check(board, trace, 1); // counter-claims face the same checker, but are not revised
            }
        } catch (RuntimeException e) {
            log.warn("Bear case failed: {}", e.toString());
            note(board, trace, "bear-case-agent", "FAILED", String.valueOf(e.getMessage()));
        }
    }

    /** A conflict with one checked side is settled by the verdicts. With two, neither goes in as fact. */
    private void resolveConflicts(Blackboard board, List<TraceEntry> trace) {
        for (ConflictDetector.Conflict c : conflicts.find(board.claims())) {
            List<ConflictDetector.Side> held = c.sides().stream().filter(s -> board.isAccepted(s.claimId())).toList();
            List<Double> values = held.stream().map(ConflictDetector.Side::value).distinct().toList();
            String what = c.company() + " " + c.metric() + " " + c.period();
            if (values.size() == 1) {
                note(board, trace, "fact-checker", "RESOLVED", what + " is " + values.get(0));
            } else if (values.size() > 1) {
                board.addVerdicts(held.stream().map(s -> new Verdict(s.claimId(), Verdict.Outcome.UNRESOLVED,
                        "Supported, but disagrees with another supported claim about " + what + ".")).toList());
                note(board, trace, "fact-checker", "UNRESOLVED", what + " reported as " + values);
            }
        }
    }

    private void note(Blackboard board, List<TraceEntry> trace, String who, String outcome, String detail) {
        trace.add(new TraceEntry("-", who, "-", outcome, detail, clock.millis() - board.startedAtMillis(), 0, 0));
        log.info("{} -> {}: {}", who, outcome, detail);
    }
}
