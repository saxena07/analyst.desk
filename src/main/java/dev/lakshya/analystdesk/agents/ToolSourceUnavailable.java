package dev.lakshya.analystdesk.agents;

/** The tool server could not be reached or did not list its tools. The agent cannot do its job. */
public class ToolSourceUnavailable extends RuntimeException {
    public ToolSourceUnavailable(String message, Throwable cause) {
        super(message, cause);
    }
}
