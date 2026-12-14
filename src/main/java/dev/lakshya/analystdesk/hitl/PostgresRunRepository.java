package dev.lakshya.analystdesk.hitl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component
public class PostgresRunRepository implements RunRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper();
    private volatile boolean schemaReady;

    public PostgresRunRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private void ensureSchema() {
        if (!schemaReady) {
            jdbc.execute("""
                    CREATE TABLE IF NOT EXISTS run_states (
                        run_id     text PRIMARY KEY,
                        state      text NOT NULL,
                        run        jsonb NOT NULL,
                        updated_at timestamptz NOT NULL DEFAULT now()
                    )""");
            schemaReady = true;
        }
    }

    @Override
    public void save(Run run) {
        ensureSchema();
        try {
            jdbc.update("""
                    INSERT INTO run_states (run_id, state, run) VALUES (?, ?, ?::jsonb)
                    ON CONFLICT (run_id) DO UPDATE SET state = EXCLUDED.state, run = EXCLUDED.run, updated_at = now()""",
                    run.runId(), run.state().name(), json.writeValueAsString(run));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialise run " + run.runId(), e);
        }
    }

    @Override
    public Optional<Run> find(String runId) {
        ensureSchema();
        // The state column wins: transition() changes it without rewriting the JSON.
        return jdbc.query("SELECT state, run::text FROM run_states WHERE run_id = ?", (rs, i) -> {
            try {
                Run run = json.readValue(rs.getString(2), Run.class);
                return run.with(RunState.valueOf(rs.getString(1)), run.pending());
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("Stored run " + runId + " cannot be read", e);
            }
        }, runId).stream().findFirst();
    }

    @Override
    public boolean transition(String runId, RunState from, RunState to) {
        ensureSchema();
        return jdbc.update("UPDATE run_states SET state = ?, updated_at = now() WHERE run_id = ? AND state = ?",
                to.name(), runId, from.name()) == 1;
    }
}
