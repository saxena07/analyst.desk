package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.AgentResult;

/** How one dispatched step came back. startedAtMillis is when it began work, after any wait for a permit. */
public record MergeResult(PlanStep step, Outcome outcome, AgentResult result, long startedAtMillis, long millis) {

    /** SUCCEEDED: the specialist returned DONE or NEEDS. */
    public enum Outcome { SUCCEEDED, FAILED, TIMED_OUT }
}
