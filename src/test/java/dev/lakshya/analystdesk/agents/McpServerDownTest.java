package dev.lakshya.analystdesk.agents;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Break it: the client points at a port nothing listens on. The app must still start, and the agent must fail fast. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.ai.google.genai.api-key=dummy-key-not-used",
        "spring.ai.mcp.client.request-timeout=3s",
        "spring.ai.mcp.client.streamable-http.connections.analyst-desk.url=http://localhost:1"})
class McpServerDownTest {

    @Autowired McpToolSource source;

    @Test
    void theAppStartsAndDiscoveryFailsWithAClearError() {
        assertThat(source).isNotNull();
        assertThatThrownBy(source::tools)
                .isInstanceOf(ToolSourceUnavailable.class)
                .hasMessageContaining("Could not list tools");
    }
}
