package dev.lakshya.analystdesk.agents;

import dev.lakshya.analystdesk.tools.ToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.tool.ToolCallback;

import java.util.List;

/**
 * Where an agent gets its tools from.
 * LESSON: the loop asks "what tools exist?" instead of hard-coding them. It does not know, or care,
 * whether a tool is a Java method in this process or a function on another server.
 * (Only an MCP implementation exists for now; the interface is what lets a local one be added back later.)
 */
@FunctionalInterface
public interface ToolSource {

    List<ToolCallback> tools();

    /** Runs a model-requested call against an already-discovered tool list. */
    static String execute(List<ToolCallback> tools, ToolCall call) {
        Logger log = LoggerFactory.getLogger(ToolSource.class);
        ToolCallback tool = tools.stream().filter(t -> t.getToolDefinition().name().equals(call.name())).findFirst().orElse(null);
        if (tool == null) {
            log.warn("Model requested unknown tool {}", call.name());
            return ToolResult.error("UNKNOWN_TOOL", "There is no tool named " + call.name(),
                    "Available tools: " + tools.stream().map(t -> t.getToolDefinition().name()).toList()).json();
        }
        try {
            return tool.call(call.arguments());
        } catch (RuntimeException e) {
            // Bad arguments, or a transport problem on one call. The loop must survive; the model gets an error.
            log.warn("Tool {} failed", call.name(), e);
            Throwable t = e;
            while (t.getCause() != null) {
                t = t.getCause();
            }
            String m = String.valueOf(t.getMessage());
            return ToolResult.error("INVALID_INPUT", "The call to " + call.name() + " failed: " + (m.length() > 200 ? m.substring(0, 200) : m),
                    "Check the argument names and types against the tool's input schema and try again.").json();
        }
    }
}
