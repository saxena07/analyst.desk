package dev.lakshya.analystdesk.hitl;

import java.util.Optional;

/** Durable storage for runs. An interface so tests need no database. */
public interface RunRepository {

    void save(Run run);

    Optional<Run> find(String runId);

    /** Moves a run from one state to another only if it is still in the first: two approvals cannot both win. */
    boolean transition(String runId, RunState from, RunState to);
}
