package dev.lakshya.analystdesk.agents;

import java.util.List;

/** The loop either answered or ran out of steps or tokens. A caller must be able to tell which. */
public record LoopResult(Status status, String answer, int stepsUsed, int totalTokens, String message,
                         List<LoopTrace.Entry> trace) {

    public enum Status { ANSWERED, STOPPED_AT_LIMIT }

    static LoopResult answered(String answer, int steps, int tokens, LoopTrace trace) {
        return new LoopResult(Status.ANSWERED, answer, steps, tokens, null, trace.entries());
    }

    static LoopResult stoppedAtLimit(int maxSteps, int tokens, LoopTrace trace) {
        return new LoopResult(Status.STOPPED_AT_LIMIT, null, maxSteps, tokens,
                "Stopped after " + maxSteps + " steps without a final answer; the answer is incomplete.",
                trace.entries());
    }

    static LoopResult stoppedAtTokenBudget(int step, int tokens, int budget, LoopTrace trace) {
        return new LoopResult(Status.STOPPED_AT_LIMIT, null, step, tokens,
                "Stopped at step " + step + ": used " + tokens + " tokens, over the budget of " + budget
                        + "; the answer is incomplete.",
                trace.entries());
    }
}
