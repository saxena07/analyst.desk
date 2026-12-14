package dev.lakshya.analystdesk.coordinator;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/** One row per run, holding the whole blackboard as JSON, rewritten after every step. */
@Component
public class PostgresRunStore implements RunStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper();
    private volatile boolean schemaReady;

    public PostgresRunStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Created on first use, like the chunks table, so the app and its tests start without a database. */
    private void ensureSchema() {
        if (!schemaReady) {
            jdbc.execute("""
                    CREATE TABLE IF NOT EXISTS runs (
                        run_id     text PRIMARY KEY,
                        question   text NOT NULL,
                        status     text NOT NULL,
                        board      jsonb NOT NULL,
                        updated_at timestamptz NOT NULL DEFAULT now()
                    )""");
            schemaReady = true;
        }
    }

    @Override
    public void save(Blackboard.Snapshot s) {
        ensureSchema();
        try {
            jdbc.update("""
                    INSERT INTO runs (run_id, question, status, board) VALUES (?, ?, ?, ?::jsonb)
                    ON CONFLICT (run_id) DO UPDATE SET status = EXCLUDED.status, board = EXCLUDED.board, updated_at = now()""",
                    s.runId(), s.question(), s.status().name(), json.writeValueAsString(s));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialise the blackboard", e);
        }
    }

    @Override
    public Optional<String> find(String runId) {
        ensureSchema();
        List<String> rows = jdbc.queryForList("SELECT board::text FROM runs WHERE run_id = ?", String.class, runId);
        return rows.stream().findFirst();
    }
}
