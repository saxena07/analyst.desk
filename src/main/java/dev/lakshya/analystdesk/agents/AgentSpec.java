package dev.lakshya.analystdesk.agents;

import java.util.List;

/**
 * Everything that makes one specialist different from another, as data: its role, its prompt, the ONLY tools it
 * may use, and its limits. The code that runs a specialist is the same for all of them.
 */
public record AgentSpec(String name, String description, String prompt, List<String> allowedTools,
                        int maxSteps, int maxTokens) {

    public AgentSpec {
        if (name == null || name.isBlank() || prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("An agent spec needs a name and a prompt");
        }
        if (allowedTools == null || allowedTools.isEmpty()) {
            throw new IllegalArgumentException("Agent " + name + " must list at least one allowed tool");
        }
        if (maxSteps < 1) {
            throw new IllegalArgumentException("Agent " + name + ": maxSteps must be at least 1");
        }
        allowedTools = List.copyOf(allowedTools);
    }
}
