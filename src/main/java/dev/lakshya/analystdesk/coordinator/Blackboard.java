package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.AgentResult;
import dev.lakshya.analystdesk.agents.AgentResult.Claim;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The shared state of ONE run. LESSON: single writer. Every method that changes the board is package-private, so
 * only the coordinator package (the Director) can write. A specialist never sees this object: it gets a read-only
 * text slice from contextFor(). If two agents could write here, the order of their writes would decide the answer.
 */
public class Blackboard {

    public enum Status { RUNNING, COMPLETE, PARTIAL }

    /** UNRESOLVED: the step needs something no specialist can supply. HANDED_OFF: its need became a new step. */
    public enum StepStatus { PENDING, RUNNING, DONE, HANDED_OFF, UNRESOLVED, FAILED, SKIPPED }

    public record StepState(PlanStep step, StepStatus status, String detail, String handedOffTo) {
    }

    public record ClaimEntry(String stepId, String agent, Claim claim) {
    }

    public record OpenNeed(String stepId, String agent, String need, String reason) {
    }

    public record Snapshot(String runId, String question, Status status, List<StepState> steps, List<ClaimEntry> claims,
                           List<OpenNeed> openNeeds, int stepsRun, int tokensUsed) {
    }

    private final String runId;
    private final String question;
    private final long startedAtMillis;
    private final Map<String, StepState> steps = new LinkedHashMap<>();
    private final List<ClaimEntry> claims = new ArrayList<>();
    private final List<OpenNeed> openNeeds = new ArrayList<>();
    private final Map<String, Integer> handoffs = new HashMap<>();
    private Status status = Status.RUNNING;
    private int stepsRun;
    private int tokensUsed;

    private Blackboard(String runId, String question, long startedAtMillis) {
        this.runId = runId;
        this.question = question;
        this.startedAtMillis = startedAtMillis;
    }

    public static Blackboard start(String runId, String question, Plan plan, long nowMillis) {
        Blackboard b = new Blackboard(runId, question, nowMillis);
        plan.steps().forEach(s -> b.steps.put(s.id(), new StepState(s, StepStatus.PENDING, null, null)));
        return b;
    }

    // ---- reads: anyone may look ----

    public String runId() {
        return runId;
    }

    public String question() {
        return question;
    }

    public Status status() {
        return status;
    }

    public long startedAtMillis() {
        return startedAtMillis;
    }

    public int stepsRun() {
        return stepsRun;
    }

    public int tokensUsed() {
        return tokensUsed;
    }

    public List<StepState> steps() {
        return List.copyOf(steps.values());
    }

    public Optional<StepState> step(String id) {
        return Optional.ofNullable(steps.get(id));
    }

    public List<ClaimEntry> claims() {
        return List.copyOf(claims);
    }

    public List<OpenNeed> openNeeds() {
        return List.copyOf(openNeeds);
    }

    public int handoffsFor(String key) {
        return handoffs.getOrDefault(key, 0);
    }

    public List<StepState> unfinished() {
        return steps.values().stream()
                .filter(s -> s.status() == StepStatus.PENDING || s.status() == StepStatus.RUNNING).toList();
    }

    /** A handed-off step is only as done as the step its need became. */
    public StepStatus effectiveStatus(String id) {
        StepState s = steps.get(id);
        return s.status() == StepStatus.HANDED_OFF ? effectiveStatus(s.handedOffTo()) : s.status();
    }

    /** What a specialist is allowed to know about earlier work: the claims of the steps it depends on, as text. */
    public String contextFor(PlanStep step) {
        StringBuilder sb = new StringBuilder();
        for (String dep : step.dependsOn()) {
            for (String id : chain(dep)) {
                for (ClaimEntry c : claims) {
                    if (c.stepId().equals(id)) {
                        sb.append("- (").append(c.agent()).append(", step ").append(id).append(") ").append(c.claim().text())
                                .append(" [").append(String.join(", ", c.claim().citations())).append("]\n");
                    }
                }
            }
        }
        return sb.toString();
    }

    private List<String> chain(String id) {
        List<String> ids = new ArrayList<>();
        for (String cur = id; cur != null; cur = steps.get(cur).handedOffTo()) {
            ids.add(cur);
        }
        return ids;
    }

    public Snapshot snapshot() {
        return new Snapshot(runId, question, status, steps(), claims(), openNeeds(), stepsRun, tokensUsed);
    }

    // ---- writes: the Director only (package-private) ----

    void markRunning(String id) {
        replace(id, StepStatus.RUNNING, null, null);
        stepsRun++;
    }

    void recordClaims(String id, String agent, List<Claim> newClaims) {
        newClaims.forEach(c -> claims.add(new ClaimEntry(id, agent, c)));
        replace(id, StepStatus.DONE, newClaims.size() + " claim(s)", null);
    }

    void handOff(String fromId, PlanStep newStep, String key) {
        steps.put(newStep.id(), new StepState(newStep, StepStatus.PENDING, "added because " + fromId + " needed it", null));
        handoffs.merge(key, 1, Integer::sum);
        replace(fromId, StepStatus.HANDED_OFF, "handed to " + newStep.id() + " (" + newStep.agent() + ")", newStep.id());
    }

    void unresolved(String id, String agent, String need, String reason) {
        openNeeds.add(new OpenNeed(id, agent, need, reason));
        replace(id, StepStatus.UNRESOLVED, reason, null);
    }

    void fail(String id, AgentResult.ErrorInfo error) {
        replace(id, StepStatus.FAILED, error.code() + ": " + error.message(), null);
    }

    void skip(String id, String reason) {
        replace(id, StepStatus.SKIPPED, reason, null);
    }

    void addUsage(AgentResult.Usage usage) {
        if (usage != null) {
            tokensUsed += usage.tokens();
        }
    }

    void finish(Status finalStatus) {
        this.status = finalStatus;
    }

    private void replace(String id, StepStatus status, String detail, String handedOffTo) {
        steps.put(id, new StepState(steps.get(id).step(), status, detail, handedOffTo));
    }
}
