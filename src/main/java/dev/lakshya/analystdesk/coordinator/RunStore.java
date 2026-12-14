package dev.lakshya.analystdesk.coordinator;

import java.util.Optional;

/** Where a run's blackboard is kept. An interface so tests need no database. */
public interface RunStore {

    void save(Blackboard.Snapshot snapshot);

    /** The saved board as JSON, or empty if there is no such run. */
    Optional<String> find(String runId);
}
