package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.AgentResult;
import dev.lakshya.analystdesk.agents.AgentResult.Claim;
import dev.lakshya.analystdesk.coordinator.ConflictDetector.Conflict;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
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

    /** PARTIAL: some claims, and something nobody can supply. UNRESOLVED: the step needs something no specialist can supply. HANDED_OFF: its need became a new step. */
    public enum StepStatus { PENDING, RUNNING, DONE, PARTIAL, HANDED_OFF, UNRESOLVED, FAILED, SKIPPED }

    public record StepState(PlanStep step, StepStatus status, String detail, String handedOffTo) {
    }

    public record ClaimEntry(String id, String stepId, String agent, Claim claim) {
    }

    public record OpenNeed(String stepId, String agent, String need, String reason) {
    }

    public record Snapshot(String runId, String question, Status status, List<StepState> steps, List<ClaimEntry> claims,
                           List<OpenNeed> openNeeds, List<Conflict> conflicts, List<ClaimEntry> bearClaims, Map<String, Verdict> verdicts,
                           int stepsRun, int tokensUsed) {
    }

    private final String runId;
    private final String question;
    private final long startedAtMillis;
    private final Map<String, StepState> steps = new LinkedHashMap<>();
    private final List<ClaimEntry> claims = new ArrayList<>();
    private final List<OpenNeed> openNeeds = new ArrayList<>();
    private final List<Conflict> conflicts = new ArrayList<>();
    private final List<ClaimEntry> bearClaims = new ArrayList<>();
    private final Map<String, Verdict> verdicts = new LinkedHashMap<>();
    private final Set<String> superseded = new LinkedHashSet<>();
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

    /** Everything on the board, for durable storage. */
    public BoardState export(long nowMillis) {
        Map<String, Map<String, String>> evidence = new LinkedHashMap<>();
        allClaims().forEach(c -> evidence.put(c.id(), c.claim().evidence()));
        return new BoardState(steps(), claims(), bearClaims(), evidence, openNeeds(), conflicts(), verdicts(),
                new HashMap<>(handoffs), new LinkedHashSet<>(superseded), status, stepsRun, tokensUsed, nowMillis - startedAtMillis);
    }

    static Blackboard restore(String runId, String question, BoardState s, long nowMillis) {
        Blackboard b = new Blackboard(runId, question, nowMillis - s.activeMillis());
        s.steps().forEach(st -> b.steps.put(st.step().id(), st));
        s.claims().forEach(c -> b.claims.add(withEvidence(c, s.evidence())));
        s.bearClaims().forEach(c -> b.bearClaims.add(withEvidence(c, s.evidence())));
        b.openNeeds.addAll(s.openNeeds());
        b.conflicts.addAll(s.conflicts());
        b.verdicts.putAll(s.verdicts());
        b.handoffs.putAll(s.handoffs());
        b.superseded.addAll(s.superseded());
        b.status = s.status();
        b.stepsRun = s.stepsRun();
        b.tokensUsed = s.tokensUsed();
        return b;
    }

    private static ClaimEntry withEvidence(ClaimEntry c, Map<String, Map<String, String>> evidence) {
        Claim old = c.claim();
        return new ClaimEntry(c.id(), c.stepId(), c.agent(),
                new Claim(old.text(), old.citations(), old.confidence(), old.fact(), evidence.get(c.id())));
    }

    private List<ClaimEntry> allClaims() {
        List<ClaimEntry> all = new ArrayList<>(claims);
        all.addAll(bearClaims);
        return all;
    }

    /** True if a revision replaced this rejected claim. */
    public boolean isSuperseded(String claimId) {
        return superseded.contains(claimId);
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

    public List<Conflict> conflicts() {
        return List.copyOf(conflicts);
    }

    public List<ClaimEntry> bearClaims() {
        return List.copyOf(bearClaims);
    }

    public Map<String, Verdict> verdicts() {
        return new LinkedHashMap<>(verdicts);
    }

    /** Claims, including counter-claims, that nobody has judged yet. */
    public List<ClaimEntry> pendingClaims() {
        List<ClaimEntry> all = new ArrayList<>(claims);
        all.addAll(bearClaims);
        all.removeIf(c -> verdicts.containsKey(c.id()));
        return all;
    }

    public boolean isAccepted(String claimId) {
        Verdict v = verdicts.get(claimId);
        return v != null && v.outcome() == Verdict.Outcome.ACCEPTED;
    }

    public int handoffsFor(String key) {
        return handoffs.getOrDefault(key, 0);
    }

    public List<StepState> unfinished() {
        return steps.values().stream()
                .filter(s -> s.status() == StepStatus.PENDING || s.status() == StepStatus.RUNNING).toList();
    }

    /** The agents whose handoffs led to this step, nearest first. Empty for a step from the plan. */
    public List<String> requestersOf(String id) {
        List<String> agents = new ArrayList<>();
        String current = id;
        while (current != null) {
            String child = current;
            current = steps.values().stream().filter(x -> child.equals(x.handedOffTo()))
                    .map(x -> x.step().id()).findFirst().orElse(null);
            if (current != null) {
                agents.add(steps.get(current).step().agent());
            }
        }
        return agents;
    }

    /**
     * A handed-off step is only as done as the step its need became. But if that handoff leads nowhere, whatever was
     * found along the way still counts: the step is PARTIAL, not lost.
     */
    public StepStatus effectiveStatus(String id) {
        StepState s = steps.get(id);
        if (s.status() != StepStatus.HANDED_OFF) {
            return s.status();
        }
        StepStatus next = effectiveStatus(s.handedOffTo());
        boolean deadEnd = next == StepStatus.FAILED || next == StepStatus.UNRESOLVED || next == StepStatus.SKIPPED;
        return deadEnd && claims.stream().anyMatch(c -> c.stepId().equals(id)) ? StepStatus.PARTIAL : next;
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

    /** The claims contextFor() would write out, for compaction. */
    public List<ClaimEntry> claimsFor(PlanStep step) {
        List<ClaimEntry> out = new ArrayList<>();
        for (String dep : step.dependsOn()) {
            for (String id : chain(dep)) {
                claims.stream().filter(c -> c.stepId().equals(id)).forEach(out::add);
            }
        }
        return out;
    }

    private List<String> chain(String id) {
        List<String> ids = new ArrayList<>();
        for (String cur = id; cur != null; cur = steps.get(cur).handedOffTo()) {
            ids.add(cur);
        }
        return ids;
    }

    public Snapshot snapshot() {
        return new Snapshot(runId, question, status, steps(), claims(), openNeeds(), conflicts(), bearClaims(), verdicts(), stepsRun, tokensUsed);
    }

    // ---- writes: the Director only (package-private) ----

    void markRunning(String id) {
        replace(id, StepStatus.RUNNING, null, null);
        stepsRun++;
    }

    void recordClaims(String id, String agent, List<Claim> newClaims) {
        newClaims.forEach(c -> claims.add(new ClaimEntry("c" + (claims.size() + 1), id, agent, c)));
        replace(id, StepStatus.DONE, newClaims.size() + " claim(s)", null);
    }

    /** Claims found by a step that still needs something. The step's status is decided by what happens to the need. */
    void addClaims(String id, String agent, List<Claim> found) {
        found.forEach(c -> claims.add(new ClaimEntry("c" + (claims.size() + 1), id, agent, c)));
    }

    /** Some of it was found and nobody can supply the rest: later steps may still use what there is. */
    void partial(String id, String agent, String need, String reason) {
        openNeeds.add(new OpenNeed(id, agent, need, reason));
        replace(id, StepStatus.PARTIAL, reason, null);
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

    /** Replaces the list: conflicts are recalculated from all claims after each batch. */
    void recordConflicts(List<Conflict> found) {
        conflicts.clear();
        conflicts.addAll(found);
    }

    /** Raw tool output has done its job once a claim is accepted: keep the claim, drop the bulk. */
    void clearAcceptedEvidence() {
        claims.replaceAll(c -> isAccepted(c.id()) ? withEvidence(c, Map.of()) : c);
        bearClaims.replaceAll(c -> isAccepted(c.id()) ? withEvidence(c, Map.of()) : c);
    }

    void supersede(String claimId) {
        superseded.add(claimId);
    }

    void addVerdicts(List<Verdict> found) {
        found.forEach(v -> verdicts.put(v.claimId(), v));
    }

    void addBearClaims(List<Claim> found) {
        found.forEach(c -> bearClaims.add(new ClaimEntry("b" + (bearClaims.size() + 1), "bear", "bear-case-agent", c)));
    }

    /** A revision is an extra step, not part of the plan. */
    void addStep(PlanStep step, String why) {
        steps.put(step.id(), new StepState(step, StepStatus.PENDING, why, null));
    }

    void finish(Status finalStatus) {
        this.status = finalStatus;
    }

    private void replace(String id, StepStatus status, String detail, String handedOffTo) {
        steps.put(id, new StepState(steps.get(id).step(), status, detail, handedOffTo));
    }
}
