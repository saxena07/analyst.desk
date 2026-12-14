package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.api.ResearchNote;
import dev.lakshya.analystdesk.coordinator.Blackboard.ClaimEntry;
import dev.lakshya.analystdesk.coordinator.Blackboard.OpenNeed;
import dev.lakshya.analystdesk.coordinator.Blackboard.StepState;
import dev.lakshya.analystdesk.coordinator.ConflictDetector.Conflict;

import java.util.List;
import java.util.Map;

/**
 * What the Director returns. COMPLETE: no step was left to run (some may have failed or be unresolved: read `steps`
 * and `openNeeds`). PARTIAL: the budget tripped and `unfinished` lists what never ran. FAILED: there was no plan.
 */
public record RunResult(String runId, Status status, String question, String reason, List<ClaimEntry> claims,
                        List<OpenNeed> openNeeds, List<Conflict> conflicts, List<StepState> steps, List<String> unfinished,
                        List<TraceEntry> trace, int stepsRun, int tokensUsed, long millis, Map<String, Verdict> verdicts,
                        List<ClaimEntry> bearClaims, ResearchNote note) {

    public enum Status { COMPLETE, PARTIAL, FAILED }

    /** One line of the run trace. outcome: DONE, PARTIAL, HANDOFF, UNRESOLVED, FAILED, SKIPPED or BUDGET. */
    public record TraceEntry(String stepId, String agent, String instruction, String outcome, String detail,
                             long startMillis, long millis, int tokens, int contextTokens) {

        public TraceEntry(String stepId, String agent, String instruction, String outcome, String detail,
                          long startMillis, long millis, int tokens) {
            this(stepId, agent, instruction, outcome, detail, startMillis, millis, tokens, 0);
        }
    }

    static RunResult failed(String runId, String question, String reason, long millis) {
        return new RunResult(runId, Status.FAILED, question, reason, List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), 0, 0, millis,
                Map.of(), List.of(), null);
    }
}
