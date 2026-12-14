package dev.lakshya.analystdesk.agents;

import dev.lakshya.analystdesk.agents.AgentResult.Confidence;
import dev.lakshya.analystdesk.agents.AgentResult.Status;
import dev.lakshya.analystdesk.llm.StructuredCaller;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

class SpecialistAgentTest {

    static final String CHUNK = "HDFCBANK-FY24-annual-report-p328-c1";

    /** A fake model: replies come from a function of the call number; every prompt is recorded. */
    static class FakeModel implements ChatModel {
        final Function<Integer, AssistantMessage> script;
        final List<Prompt> prompts = new ArrayList<>();

        FakeModel(Function<Integer, AssistantMessage> script) {
            this.script = script;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            prompts.add(prompt);
            return new ChatResponse(List.of(new Generation(script.apply(prompts.size()))));
        }

        List<String> toolNamesOffered() {
            return ((ToolCallingChatOptions) prompts.get(0).getOptions()).getToolCallbacks().stream()
                    .map(t -> t.getToolDefinition().name()).toList();
        }
    }

    static ToolCallback tool(String name, String result) {
        ToolDefinition def = DefaultToolDefinition.builder().name(name).description(name).inputSchema("{}").build();
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return def;
            }

            @Override
            public String call(String toolInput) {
                return result;
            }
        };
    }

    static AssistantMessage asks(String tool, String json) {
        return AssistantMessage.builder().content("").toolCalls(List.of(new ToolCall("1", "function", tool, json))).build();
    }

    /** Every tool the server has, as MCP would list them. */
    static final String PASSAGES = "{\"ok\":true,\"data\":[{\"chunkId\":\"" + CHUNK + "\",\"page\":328,\"text\":\"additions 27,980.95\"}]}";
    /** What the loop really sees through the MCP client: the JSON above, wrapped inside a JSON string (quotes escaped). */
    static final String MCP_WRAPPED = "[{\"text\":\"" + PASSAGES.replace("\"", "\\\"") + "\"}]";

    static List<ToolCallback> serverTools() {
        return List.of(tool("getFinancials", "{\"ok\":true}"), tool("compareMetric", "{\"ok\":true}"),
                tool("computeCagr", "{\"ok\":true}"), tool("searchFilings", MCP_WRAPPED), tool("saveNote", "{\"ok\":true}"));
    }

    /** A formatter that returns a fixed Draft instead of calling a model. */
    static class FakeFormatter extends StructuredCaller {
        final SpecialistAgent.Draft draft;
        int calls;

        FakeFormatter(SpecialistAgent.Draft draft) {
            super(null, null);
            this.draft = draft;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T callTyped(String prompt, Class<T> type, int maxAttempts) {
            calls++;
            return (T) draft;
        }
    }

    static AgentSpec spec(String name, int maxSteps, int maxTokens, String... tools) {
        return new AgentSpec(name, "d", "p", List.of(tools), maxSteps, maxTokens);
    }

    static SpecialistAgent agent(AgentSpec spec, FakeModel model, List<ToolCallback> tools, StructuredCaller caller) {
        ManualAgentLoop loop = new ManualAgentLoop(model, () -> tools, new ByteArrayResource("unused".getBytes()));
        return new SpecialistAgent(spec, "You are a test specialist.", () -> tools, loop, caller, 1);
    }

    static Task task(String instruction) {
        return new Task("t1", instruction, Map.of("company", "HDFCBANK"));
    }

    @Test
    void aSpecialistIsOnlyGivenItsAllowedTools() {
        FakeModel model = new FakeModel(n -> new AssistantMessage("NEEDS: nothing, test only"));
        agent(spec("quant-analyst", 3, 0, "getFinancials", "computeCagr", "compareMetric"), model, serverTools(),
                new FakeFormatter(null)).run(task("anything"));
        assertThat(model.toolNamesOffered()).containsExactlyInAnyOrder("getFinancials", "computeCagr", "compareMetric")
                .doesNotContain("searchFilings", "saveNote");

        FakeModel model2 = new FakeModel(n -> new AssistantMessage("NEEDS: nothing, test only"));
        agent(spec("filing-analyst", 3, 0, "searchFilings"), model2, serverTools(), new FakeFormatter(null)).run(task("anything"));
        assertThat(model2.toolNamesOffered()).containsExactly("searchFilings");
    }

    @Test
    void aNumericTaskForTheFilingAnalystComesBackAsNeedsNotAGuess() {
        FakeModel model = new FakeModel(n -> new AssistantMessage("NEEDS: numeric computation by the Quant Analyst (CAGR of GNPA)"));
        FakeFormatter formatter = new FakeFormatter(null);
        AgentResult r = agent(spec("filing-analyst", 3, 0, "searchFilings"), model, serverTools(), formatter)
                .run(task("Compute the CAGR of HDFC gross NPA FY22 to FY24"));

        assertThat(r.status()).isEqualTo(Status.NEEDS);
        assertThat(r.needs()).contains("numeric computation");
        assertThat(r.claims()).isEmpty();
        assertThat(formatter.calls).isZero(); // a NEEDS reply is read by code; no second model call
    }

    @Test
    void needsNamesTheSpecialistThatCanHelpSoTheCoordinatorCanRouteIt() {
        FakeModel named = new FakeModel(n -> new AssistantMessage("NEEDS(quant-analyst): the CAGR of gross NPA, FY22 to FY24"));
        AgentResult r = agent(spec("filing-analyst", 3, 0, "searchFilings"), named, serverTools(), new FakeFormatter(null)).run(task("q"));
        assertThat(r.status()).isEqualTo(Status.NEEDS);
        assertThat(r.needsFrom()).isEqualTo("quant-analyst");
        assertThat(r.needs()).isEqualTo("the CAGR of gross NPA, FY22 to FY24");

        FakeModel unnamed = new FakeModel(n -> new AssistantMessage("NEEDS: nothing about this in the filings"));
        AgentResult r2 = agent(spec("filing-analyst", 3, 0, "searchFilings"), unnamed, serverTools(), new FakeFormatter(null)).run(task("q"));
        assertThat(r2.needsFrom()).isNull();
        assertThat(r2.needs()).isEqualTo("nothing about this in the filings");
    }

    @Test
    void findingsBeforeANeedsLineAreKeptAndStillCitationChecked() {
        FakeModel model = new FakeModel(n -> n == 1 ? asks("getFinancials", "{\"company\":\"HDFCBANK\"}")
                : new AssistantMessage("GNPA was 1.24% (getFinancials(HDFCBANK, GNPA_PCT, FY24))\nNEEDS: the rupee amount"));
        var draft = new SpecialistAgent.Draft(Status.DONE, List.of(
                new SpecialistAgent.DraftClaim("GNPA was 1.24%", List.of("getFinancials(HDFCBANK, GNPA_PCT, FY24)"), Confidence.HIGH),
                new SpecialistAgent.DraftClaim("Invented", List.of("made-up-id"), Confidence.HIGH)), null);

        AgentResult r = agent(spec("quant-analyst", 4, 0, "getFinancials"), model, serverTools(), new FakeFormatter(draft)).run(task("q"));

        assertThat(r.status()).isEqualTo(Status.NEEDS);
        assertThat(r.needs()).isEqualTo("the rupee amount");
        assertThat(r.claims()).extracting(AgentResult.Claim::text).containsExactly("GNPA was 1.24%");
        assertThat(r.warnings()).hasSize(1);
    }

    @Test
    void aFigureIsKeptOnlyIfItIsWrittenInTheClaim() {
        FakeModel model = new FakeModel(n -> n == 1 ? asks("getFinancials", "{}") : new AssistantMessage("GNPA 1.24"));
        String cite = "getFinancials(HDFCBANK, GNPA_PCT, FY24)";
        var draft = new SpecialistAgent.Draft(Status.DONE, List.of(
                new SpecialistAgent.DraftClaim("GNPA was 1.24%", List.of(cite), Confidence.HIGH,
                        new AgentResult.Fact("HDFCBANK", "GNPA_PCT", "FY24", 1.24, "PERCENT")),
                new SpecialistAgent.DraftClaim("GNPA was 1.24%", List.of(cite), Confidence.HIGH,
                        new AgentResult.Fact("HDFCBANK", "GNPA_PCT", "FY24", 9.9, "PERCENT"))), null);

        AgentResult r = agent(spec("quant-analyst", 4, 0, "getFinancials"), model, serverTools(), new FakeFormatter(draft)).run(task("q"));

        assertThat(r.claims().get(0).fact().value()).isEqualTo(1.24);
        assertThat(r.claims().get(1).fact()).isNull();
    }

    @Test
    void aSpecialistWhoseToolDoesNotExistReturnsNeedsWithoutCallingTheModel() {
        FakeModel model = new FakeModel(n -> new AssistantMessage("should never be asked"));
        AgentResult r = agent(spec("transcript-analyst", 3, 0, "searchTranscripts"), model, serverTools(), new FakeFormatter(null))
                .run(task("Did management's tone on asset quality change?"));

        assertThat(r.status()).isEqualTo(Status.NEEDS);
        assertThat(r.needs()).contains("searchTranscripts");
        assertThat(model.prompts).isEmpty();
    }

    @Test
    void aCitedAnswerIsDoneAndAnInventedCitationIsDropped() {
        FakeModel model = new FakeModel(n -> n == 1 ? asks("searchFilings", "{\"query\":\"slippages\",\"company\":\"HDFCBANK\"}")
                : new AssistantMessage("Additions were 27,980.95 crore [" + CHUNK + "]."));
        var draft = new SpecialistAgent.Draft(Status.DONE, List.of(
                new SpecialistAgent.DraftClaim("Additions were 27,980.95 crore", List.of(CHUNK), Confidence.HIGH),
                new SpecialistAgent.DraftClaim("Recoveries were huge", List.of("HDFCBANK-FY24-annual-report-p999-c9"), Confidence.HIGH)), null);

        AgentResult r = agent(spec("filing-analyst", 4, 0, "searchFilings"), model, serverTools(), new FakeFormatter(draft))
                .run(task("What did HDFC say about slippages?"));

        assertThat(r.status()).isEqualTo(Status.DONE);
        assertThat(r.claims()).hasSize(1);
        assertThat(r.claims().get(0).citations()).containsExactly(CHUNK);
        assertThat(r.warnings()).hasSize(1).first().asString().contains("Recoveries were huge");
        assertThat(r.usage().steps()).isEqualTo(2);
    }

    @Test
    void ifNoClaimHasARealCitationTheResultIsFailedNotDone() {
        FakeModel model = new FakeModel(n -> n == 1 ? asks("searchFilings", "{\"query\":\"x\"}") : new AssistantMessage("answer"));
        var draft = new SpecialistAgent.Draft(Status.DONE, List.of(
                new SpecialistAgent.DraftClaim("A claim", List.of("made-up-id"), Confidence.HIGH)), null);

        AgentResult r = agent(spec("filing-analyst", 4, 0, "searchFilings"), model, serverTools(), new FakeFormatter(draft)).run(task("q"));

        assertThat(r.status()).isEqualTo(Status.FAILED);
        assertThat(r.error().code()).isEqualTo("UNCITED_CLAIMS");
    }

    @Test
    void aToolReferenceCitationIsValidOnlyIfThatToolWasCalled() {
        FakeModel model = new FakeModel(n -> n == 1 ? asks("getFinancials", "{\"company\":\"HDFCBANK\"}") : new AssistantMessage("GNPA 3.0"));
        var draft = new SpecialistAgent.Draft(Status.DONE, List.of(
                new SpecialistAgent.DraftClaim("GNPA was 3.0%", List.of("getFinancials(HDFCBANK, GNPA_PCT, FY24)"), Confidence.HIGH),
                new SpecialistAgent.DraftClaim("CAGR was 5%", List.of("computeCagr(HDFCBANK, GNPA_PCT, FY22, FY24)"), Confidence.HIGH)), null);

        AgentResult r = agent(spec("quant-analyst", 4, 0, "getFinancials", "computeCagr"), model, serverTools(), new FakeFormatter(draft)).run(task("q"));

        assertThat(r.claims()).extracting(AgentResult.Claim::text).containsExactly("GNPA was 3.0%");
    }

    @Test
    void aBrokenModelCallGivesAFailedResultNotAnException() {
        FakeModel model = new FakeModel(n -> {
            throw new IllegalStateException("429 You exceeded your current quota");
        });
        AgentResult r = agent(spec("filing-analyst", 3, 0, "searchFilings"), model, serverTools(), new FakeFormatter(null)).run(task("q"));

        assertThat(r.status()).isEqualTo(Status.FAILED);
        assertThat(r.error().code()).isEqualTo("MODEL_ERROR");
        assertThat(r.error().message()).contains("429");
    }

    @Test
    void oldToolResultsAreClearedOnceTheCallIsOverItsCap() {
        String big = "y".repeat(60_000); // about 15,000 tokens, over the 12,000 cap on its own
        FakeModel model = new FakeModel(n -> n <= 2 ? asks("searchFilings", "{}") : new AssistantMessage("NEEDS: done"));
        agent(spec("filing-analyst", 4, 0, "searchFilings"), model, List.of(tool("searchFilings", big)), new FakeFormatter(null))
                .run(task("q"));

        List<String> sent = model.prompts.get(2).getInstructions().stream()
                .filter(m -> m instanceof org.springframework.ai.chat.messages.ToolResponseMessage)
                .map(m -> ((org.springframework.ai.chat.messages.ToolResponseMessage) m).getResponses().get(0).responseData())
                .toList();
        assertThat(sent.get(0)).startsWith("{").contains("[cleared").doesNotContain("yyyy"); // still JSON
        assertThat(sent.get(1)).contains(big); // the newest result stays
    }

    @Test
    void theStepLimitGivesFailedWithAReason() {
        FakeModel model = new FakeModel(n -> asks("searchFilings", "{\"query\":\"x\"}")); // never answers
        AgentResult r = agent(spec("filing-analyst", 2, 0, "searchFilings"), model, serverTools(), new FakeFormatter(null)).run(task("q"));

        assertThat(r.status()).isEqualTo(Status.FAILED);
        assertThat(r.error().code()).isEqualTo("LIMIT_REACHED");
        assertThat(r.usage().steps()).isEqualTo(2);
    }

    @Test
    void theShippedSpecsGiveEachSpecialistADifferentToolSet() throws IOException {
        AgentSpecs specs = new AgentSpecs();
        assertThat(specs.all()).containsOnlyKeys("filing-analyst", "quant-analyst", "transcript-analyst");
        assertThat(specs.all().get("filing-analyst").allowedTools()).containsExactly("searchFilings");
        assertThat(specs.all().get("quant-analyst").allowedTools()).containsExactlyInAnyOrder("getFinancials", "compareMetric", "computeCagr");
        assertThat(specs.all().get("transcript-analyst").allowedTools()).containsExactly("searchTranscripts");
        for (AgentSpec s : specs.list()) { // every spec points at a prompt that exists
            assertThat(new PathMatchingResourcePatternResolver().getResource("classpath:" + s.prompt()).exists())
                    .as(s.prompt()).isTrue();
        }
    }
}
