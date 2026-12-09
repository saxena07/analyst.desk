package dev.lakshya.analystdesk.agents;

public interface Agent {

    String name();

    /** Runs one task and always returns a typed result: DONE, NEEDS or FAILED. Never free text. */
    AgentResult run(Task task);
}
