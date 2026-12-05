package dev.lakshya.analystdesk.agents;

import io.modelcontextprotocol.client.McpSyncClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class McpToolSource implements ToolSource {

    private static final Logger log = LoggerFactory.getLogger(McpToolSource.class);

    private final List<McpSyncClient> clients;

    public McpToolSource(List<McpSyncClient> clients) {
        this.clients = clients;
    }

    // LESSON: tools are discovered from the server at runtime. Nothing here names getFinancials.
    // Add a tool on the server, restart, and it appears here with no change to this class or to the loop.
    @Override
    public List<ToolCallback> tools() {
        try {
            // Fetched per run (not cached), so the trace can show what discovery costs.
            ToolCallback[] found = SyncMcpToolCallbackProvider.builder().mcpClients(clients).build().getToolCallbacks();
            log.info("Discovered {} tool(s) over MCP", found.length);
            return List.of(found);
        } catch (RuntimeException e) {
            throw new ToolSourceUnavailable("Could not list tools from the MCP server: " + e.getMessage(), e);
        }
    }
}
