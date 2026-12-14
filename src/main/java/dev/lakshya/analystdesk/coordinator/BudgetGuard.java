package dev.lakshya.analystdesk.coordinator;

import java.time.Clock;
import java.util.Optional;

/** Caps on steps, tokens and wall time. Checked before every step; a trip is reported, never silent. */
public class BudgetGuard {

    private final int maxSteps;
    private final int maxTokens;
    private final long maxMillis;
    private final Clock clock;

    public BudgetGuard(int maxSteps, int maxTokens, long maxSeconds, Clock clock) {
        this.maxSteps = maxSteps;
        this.maxTokens = maxTokens;
        this.maxMillis = maxSeconds * 1000;
        this.clock = clock;
    }

    /** How many more steps may be dispatched, so a batch cannot overshoot the step cap. */
    public int remainingSteps(Blackboard board) {
        return Math.max(0, maxSteps - board.stepsRun());
    }

    /** The reason the budget is spent, or empty if the run may continue. */
    public Optional<String> exceeded(Blackboard board) {
        if (board.stepsRun() >= maxSteps) {
            return Optional.of("step budget reached (" + board.stepsRun() + " of " + maxSteps + " steps run)");
        }
        if (board.tokensUsed() >= maxTokens) {
            return Optional.of("token budget reached (" + board.tokensUsed() + " of " + maxTokens + " tokens used)");
        }
        long elapsed = clock.millis() - board.startedAtMillis();
        if (elapsed >= maxMillis) {
            return Optional.of("time budget reached (" + elapsed / 1000 + " s of " + maxMillis / 1000 + " s)");
        }
        return Optional.empty();
    }
}
