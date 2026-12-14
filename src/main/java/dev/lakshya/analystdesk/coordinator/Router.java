package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.AgentCatalog;
import dev.lakshya.analystdesk.agents.AgentResult;
import dev.lakshya.analystdesk.coordinator.Blackboard.StepState;
import dev.lakshya.analystdesk.coordinator.Blackboard.StepStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/** Decides what runs next, and turns a specialist's NEEDS into work for another specialist. Reads the board only. */
@Component
public class Router {

    /** Either the new step, or the reason no step was made. */
    public record Handoff(PlanStep step, String key, String refusal) {
    }

    private final AgentCatalog catalog;
    private final int maxHandoffs;

    public Router(AgentCatalog catalog, @Value("${analyst.coordinator.max-handoffs}") int maxHandoffs) {
        this.catalog = catalog;
        this.maxHandoffs = maxHandoffs;
    }

    /** Every pending step whose dependencies are all done: these can run at the same time. */
    public List<PlanStep> readySteps(Blackboard board) {
        return board.steps().stream()
                .filter(s -> s.status() == StepStatus.PENDING)
                .filter(s -> s.step().dependsOn().stream().allMatch(d -> board.effectiveStatus(d) == StepStatus.DONE
                        || board.effectiveStatus(d) == StepStatus.PARTIAL))
                .map(StepState::step).toList();
    }

    /** Pending steps that can never run, because something they depend on failed or could not be resolved. */
    public List<StepState> blocked(Blackboard board) {
        return board.steps().stream()
                .filter(s -> s.status() == StepStatus.PENDING)
                .filter(s -> s.step().dependsOn().stream().anyMatch(d -> switch (board.effectiveStatus(d)) {
                    case FAILED, UNRESOLVED, SKIPPED -> true;
                    default -> false;
                })).toList();
    }

    // LESSON: handoff goes through the hub. The specialist said WHO could help (needsFrom); it did not call them.
    // The Router decides whether that handoff is allowed.
    public Handoff stepFor(AgentResult result, PlanStep from, Blackboard board) {
        String target = result.needsFrom();
        String need = result.needs() == null ? "" : result.needs();
        if (target == null || target.isBlank()) {
            return refuse("no specialist can supply this: " + need);
        }
        if (target.equals(from.agent())) {
            return refuse(from.agent() + " asked for a handoff to itself");
        }
        if (catalog.find(target).isEmpty()) {
            return refuse("there is no specialist named " + target);
        }
        // LESSON: no handing back. If the target already passed work along this chain, returning it makes a loop.
        // This compares agent names, so a model cannot get round it by rewording the need.
        if (board.requestersOf(from.id()).contains(target)) {
            return refuse(target + " already passed this on, so " + from.agent() + " cannot hand it back: " + need);
        }
        // LESSON: a second stopping rule, across different chains. Without a cap, two agents can hand the same need back and forth forever.
        String key = target + "|" + need.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").strip();
        if (board.handoffsFor(key) >= maxHandoffs) {
            return refuse("the same need was already handed to " + target + " " + maxHandoffs + " times: " + need);
        }
        String id = "s" + (board.steps().size() + 1);
        String instruction = need + "\n(Requested by step " + from.id() + " for " + from.agent() + ", whose task was: "
                + from.instruction() + ")";
        return new Handoff(new PlanStep(id, target, instruction, List.of()), key, null);
    }

    private static Handoff refuse(String reason) {
        return new Handoff(null, null, reason);
    }
}
