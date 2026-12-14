package dev.lakshya.analystdesk.api;

import dev.lakshya.analystdesk.coordinator.RunResult;
import dev.lakshya.analystdesk.hitl.HumanRequest;
import dev.lakshya.analystdesk.hitl.Run;
import dev.lakshya.analystdesk.hitl.RunState;

/** What callers see of a run: where it is, what it is waiting for, and what it has so far. */
public record RunView(String runId, RunState state, String question, HumanRequest pending, RunResult result) {

    static RunView of(Run run, RunResult result) {
        return new RunView(run.runId(), run.state(), run.question(), run.pending(), result);
    }
}
