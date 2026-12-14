package dev.lakshya.analystdesk.coordinator;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.lakshya.analystdesk.hitl.EscalationPolicy;
import dev.lakshya.analystdesk.memory.Compactor;
import dev.lakshya.analystdesk.memory.ContextBuilder;
import dev.lakshya.analystdesk.memory.Procedures;
import dev.lakshya.analystdesk.memory.TokenCounter;
import dev.lakshya.analystdesk.hitl.Run;
import dev.lakshya.analystdesk.hitl.RunRepository;
import dev.lakshya.analystdesk.hitl.RunState;
import dev.lakshya.analystdesk.tools.NoteStore;
import dev.lakshya.analystdesk.tools.NotebookTools;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Runs stored as JSON, as in Postgres, so a test loses whatever would be lost in a restart. */
class MemoryRuns implements RunRepository {

    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, String> rows = new HashMap<>();
    private final Map<String, RunState> states = new HashMap<>();

    @Override
    public void save(Run run) {
        try {
            rows.put(run.runId(), json.writeValueAsString(run));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        states.put(run.runId(), run.state());
    }

    @Override
    public Optional<Run> find(String runId) {
        if (!rows.containsKey(runId)) {
            return Optional.empty();
        }
        try {
            Run run = json.readValue(rows.get(runId), Run.class);
            return Optional.of(run.with(states.get(runId), run.pending()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public boolean transition(String runId, RunState from, RunState to) {
        return states.replace(runId, from, to);
    }

    static ContextBuilder contexts() {
        return new ContextBuilder(new TokenCounter(), new Compactor(), new Procedures(), (q, k) -> List.of(), 3000);
    }

    static EscalationPolicy policy() {
        return new EscalationPolicy(0.5, 1000);
    }

    static NotebookTools notebook(NoteStore store) {
        return new NotebookTools(store);
    }
}
