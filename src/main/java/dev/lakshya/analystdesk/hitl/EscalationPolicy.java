package dev.lakshya.analystdesk.hitl;

import dev.lakshya.analystdesk.agents.AgentResult.Confidence;
import dev.lakshya.analystdesk.coordinator.Blackboard;
import dev.lakshya.analystdesk.coordinator.Blackboard.ClaimEntry;
import dev.lakshya.analystdesk.coordinator.Plan;
import dev.lakshya.analystdesk.coordinator.Verdict;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** When a person is needed. LESSON: these are rules in code. A prompt cannot be talked out of them. */
@Component
public class EscalationPolicy {

    private final double minConfidence;
    private final int tokensPerStep;

    public EscalationPolicy(@Value("${analyst.hitl.min-confidence}") double minConfidence,
                            @Value("${analyst.hitl.estimated-tokens-per-step}") int tokensPerStep) {
        this.minConfidence = minConfidence;
        this.tokensPerStep = tokensPerStep;
    }

    /** Before anything runs: the plan and roughly what it will cost. */
    public HumanRequest approvePlan(Plan plan) {
        List<String> steps = plan.steps().stream()
                .map(s -> s.id() + " " + s.agent() + " (after " + (s.dependsOn().isEmpty() ? "nothing" : String.join(", ", s.dependsOn()))
                        + "): " + s.instruction())
                .toList();
        return new HumanRequest(HumanRequest.Type.APPROVE_PLAN, "Run this plan of " + steps.size()
                + " step(s)? Rough cost: " + (long) steps.size() * tokensPerStep + " specialist tokens, more if work is handed off or revised.",
                steps, List.of("approve", "reject"));
    }

    /** After the critic: anything it could not settle, or too little confidence in what is left. */
    public Optional<HumanRequest> check(Blackboard board) {
        List<String> open = new ArrayList<>();
        for (ClaimEntry c : board.claims()) {
            Verdict v = board.verdicts().get(c.id());
            if (v != null && v.outcome() != Verdict.Outcome.ACCEPTED && !board.isSuperseded(c.id())) {
                open.add(c.id() + ": " + c.claim().text() + " | " + v.outcome() + ": " + v.reason()
                        + " | cites " + String.join(", ", c.claim().citations()));
            }
        }
        if (!open.isEmpty()) {
            return Optional.of(new HumanRequest(HumanRequest.Type.RESOLVE_CLAIMS,
                    "The checker could not settle " + open.size() + " claim(s). Which should go into the note?",
                    open, List.of("answer with acceptClaims: a list of claim ids, or an empty list", "reject to cancel the run")));
        }
        double confidence = board.claims().stream().filter(c -> board.isAccepted(c.id()))
                .mapToDouble(c -> score(c.claim().confidence())).average().orElse(0);
        if (confidence < minConfidence) {
            List<String> evidence = new ArrayList<>(board.claims().stream().map(c -> c.id() + ": " + c.claim().text()).toList());
            board.openNeeds().forEach(n -> evidence.add("missing: " + n.need()));
            return Optional.of(new HumanRequest(HumanRequest.Type.LOW_CONFIDENCE,
                    "Confidence in the accepted claims is " + Math.round(confidence * 100) + "%. Write the note anyway?",
                    evidence, List.of("answer with an empty acceptClaims list to continue", "reject to cancel the run")));
        }
        return Optional.empty();
    }

    private static double score(Confidence c) {
        return switch (c) {
            case HIGH -> 1.0;
            case MEDIUM -> 0.66;
            case LOW -> 0.33;
        };
    }
}
