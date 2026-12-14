package dev.lakshya.analystdesk.safety;

import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Set;

/** Checked before every tool execution, whatever the model was persuaded to ask for. */
@Component
public class ToolCallPolicy {

    /** Write tools never run from an agent loop: only ResearchDirector.approve() writes, after a person says yes. */
    private static final Set<String> WRITE_TOOLS = Set.of("saveNote");

    public boolean isAllowed(Collection<String> allowed, String toolName) {
        return allowed.contains(toolName) && !WRITE_TOOLS.contains(toolName);
    }
}
