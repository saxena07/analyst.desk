package dev.lakshya.analystdesk.agents;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ByteArrayResource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The agent loop, with its tools discovered and called over MCP against this app's own server. No Gemini call. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT, properties = {
        "server.port=18085",
        "spring.ai.google.genai.api-key=dummy-key-not-used",
        "spring.ai.mcp.client.streamable-http.connections.analyst-desk.url=http://localhost:18085"})
class McpToolSourceTest {

    @Autowired McpToolSource source;

    @Test
    void discoversTheServerToolsAtRuntime() {
        var names = source.tools().stream().map(t -> t.getToolDefinition().name()).toList();
        assertThat(names).containsExactlyInAnyOrder("getFinancials", "compareMetric", "computeCagr", "searchFilings");
    }

    @Test
    void theLoopRunsATraceThroughMcpAndRecordsDiscovery() {
        ChatModel fake = prompt -> new ChatResponse(List.of(new Generation(
                prompt.getInstructions().size() == 2
                        ? AssistantMessage.builder().content("").toolCalls(List.of(new ToolCall("1", "function", "getFinancials",
                        "{\"company\":\"HDFCBANK\",\"metric\":\"GNPA_PCT\",\"fiscalYear\":\"FY24\"}"))).build()
                        : new AssistantMessage("GNPA was 1.24%."))));
        var loop = new ManualAgentLoop(fake, source, new ByteArrayResource("system".getBytes()));

        LoopResult result = loop.run("HDFC GNPA FY24?", 4);

        assertThat(result.status()).isEqualTo(LoopResult.Status.ANSWERED);
        assertThat(result.trace().get(0).kind()).isEqualTo(LoopTrace.Kind.DISCOVERY);
        assertThat(result.trace().get(0).detail()).contains("getFinancials");
        var toolEntry = result.trace().stream().filter(e -> e.kind() == LoopTrace.Kind.TOOL_CALL).findFirst().orElseThrow();
        assertThat(toolEntry.detail()).contains("1.24");
    }

    @Test
    void aWriteToolIsNotVisibleToTheAgentBecauseTheServerDoesNotPublishIt() {
        assertThat(source.tools().stream().map(ToolCallback::getToolDefinition).map(d -> d.name())).doesNotContain("saveNote");
    }
}
