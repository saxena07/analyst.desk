package dev.lakshya.analystdesk.safety;

/** An append-only record of what was asked, what ran, what was refused and who approved. */
public interface AuditLog {

    void record(String kind, String actor, String detail);

    AuditLog NONE = (kind, actor, detail) -> { };
}
