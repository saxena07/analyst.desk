# Phase 5: Consuming tools through an MCP client

**Lesson:** an agent does not need to know where a tool lives. Through an MCP client it discovers tools at runtime, so the agent code is the same whether a tool is local or remote.

## What was built
- `spring-ai-starter-mcp-client` added. The connection is configured in `application.yml` (`spring.ai.mcp.client.streamable-http.connections.analyst-desk`), so there is no `McpClientConfig.java`; the starter builds the client from properties.
- `agents/ToolSource.java`: `List<ToolCallback> tools()`, plus a static `execute(tools, call)` that maps unknown tools and bad arguments to structured errors.
- `agents/McpToolSource.java`: discovers tools from the MCP server on every loop run via `SyncMcpToolCallbackProvider`.
- `ManualAgentLoop` takes a `ToolSource`, not a `ToolRegistry`. It asks for the tools once per run.
- `LoopTrace` has a new `DISCOVERY` entry (step 0) showing what discovery cost.
- `LoopController`: if the server is unreachable, `/loop/ask` returns 503.

## Decisions
- **MCP only, by your choice.** There is no `LocalToolSource` and no `analyst.tools.source` flag yet. The interface is there, so a local one is a small addition. The Phase 3 `ToolRegistry` is untouched and still used by the tool tests.
- **`initialized: false`.** The app connects to itself, and its own server is not listening yet when beans are created. The client connects on first use.
- **`toolcallback.enabled: false`.** The starter's auto-registered `ToolCallbackProvider` would be picked up by our own MCP server and re-publish the remote tools as local ones.
- **Write tools:** the agent cannot see `saveNote` because the server does not publish it. The Phase 3 `NEEDS_APPROVAL` refusal now lives only in `ToolRegistry`, so Phase 12 must re-establish it for the MCP path.
- **Elicitation: not done.** The guide makes it conditional on library support; I did not investigate it.

## Break it (decided)
Server down or wrong URL: the app still starts, and discovery fails with `ToolSourceUnavailable` -> HTTP 503. I chose fail fast. Carrying on with no tools would let the model guess numbers, which breaks "numbers come from tools". Covered by `McpServerDownTest`.

## Check it
`./mvnw test` -> 32 tests pass, 1 skipped (live). New: `McpToolSourceTest` (3), `McpServerDownTest` (1).

Live run (real Gemini, tools over MCP), "HDFCBANK gross NPA FY22 to FY24 as a CAGR":
```
0 DISCOVERY  104 ms  [computeCagr, getFinancials, compareMetric]
1 MODEL_TURN 5204 ms requested 1 tool call
1 TOOL_CALL    19 ms computeCagr(...)
2 MODEL_TURN 4986 ms final answer   -> 73.21% CAGR (SAMPLE data)
```
The MCP hop is about 100 ms for discovery (includes the initialize handshake) and a few ms per call, next to ~5 s per model turn.

Not done: the "same trace with local vs mcp" comparison (no local source), and adding a server tool to see it appear.
