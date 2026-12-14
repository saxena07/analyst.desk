package dev.lakshya.analystdesk.safety;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Rows are only ever inserted. Sensitive text is redacted before it is stored. */
@Component
public class PostgresAuditLog implements AuditLog {

    private static final Logger log = LoggerFactory.getLogger(PostgresAuditLog.class);
    private static final int MAX = 4000;

    private final JdbcTemplate jdbc;
    private volatile boolean schemaReady;

    public PostgresAuditLog(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void record(String kind, String actor, String detail) {
        try {
            if (!schemaReady) {
                jdbc.execute("""
                        CREATE TABLE IF NOT EXISTS audit_log (
                            id     bigserial PRIMARY KEY,
                            at     timestamptz NOT NULL DEFAULT now(),
                            run_id text,
                            kind   text NOT NULL,
                            actor  text NOT NULL,
                            detail text NOT NULL
                        )""");
                schemaReady = true;
            }
            String clean = Redactor.redact(detail);
            jdbc.update("INSERT INTO audit_log (run_id, kind, actor, detail) VALUES (?, ?, ?, ?)", MDC.get("runId"), kind, actor,
                    clean.length() > MAX ? clean.substring(0, MAX) : clean);
        } catch (RuntimeException e) {
            log.warn("Could not write the audit log: {}", e.toString());
        }
    }
}
