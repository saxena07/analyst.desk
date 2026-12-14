package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.hitl.RunState;

/** The action is not allowed now, for example approving a plan twice. */
public class WrongState extends RuntimeException {

    public WrongState(String runId, RunState state, String action) {
        super("Cannot " + action + " run " + runId + " while it is " + state);
    }
}
