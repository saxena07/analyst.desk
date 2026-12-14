package dev.lakshya.analystdesk.coordinator;

public class NoSuchRun extends RuntimeException {

    public NoSuchRun(String runId) {
        super("No run " + runId);
    }
}
