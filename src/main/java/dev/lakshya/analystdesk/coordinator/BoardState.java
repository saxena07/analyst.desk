package dev.lakshya.analystdesk.coordinator;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A Blackboard written out in full, so it can be rebuilt later. evidence is separate because claims hide it from
 * API responses. activeMillis is time spent working: waiting for a person does not count against the budget.
 */
public record BoardState(List<Blackboard.StepState> steps, List<Blackboard.ClaimEntry> claims,
                         List<Blackboard.ClaimEntry> bearClaims, Map<String, Map<String, String>> evidence,
                         List<Blackboard.OpenNeed> openNeeds, List<ConflictDetector.Conflict> conflicts,
                         Map<String, Verdict> verdicts, Map<String, Integer> handoffs, Set<String> superseded,
                         Blackboard.Status status, int stepsRun, int tokensUsed, long activeMillis) {
}
