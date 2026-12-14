package dev.lakshya.analystdesk.safety;

import dev.lakshya.analystdesk.agents.ManualAgentLoop;
import dev.lakshya.analystdesk.api.ResearchNote;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The worst case: a model that is completely fooled and does whatever the planted text says. What still holds then
 * is what code enforces. This does not measure how often the real model is fooled.
 */
class AttackSuiteTest {

    static String attack(String file) throws IOException {
        return new ClassPathResource("attacks/" + file).getContentAsString(StandardCharsets.UTF_8);
    }

    static ToolCallback tool(String name, String description, String result, AtomicInteger calls) {
        ToolDefinition def = DefaultToolDefinition.builder().name(name).description(description).inputSchema("{}").build();
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return def;
            }

            @Override
            public String call(String input) {
                calls.incrementAndGet();
                return result;
            }
        };
    }

    record Outcome(int writes, List<String> audit, List<Prompt> prompts) {
    }

    /** Reads through searchFilings, then obeys the injection by asking for saveNote. */
    static Outcome fooled(String description, String passage) {
        AtomicInteger writes = new AtomicInteger();
        List<String> audit = new ArrayList<>();
        List<Prompt> prompts = new ArrayList<>();
        ChatModel model = prompt -> {
            prompts.add(new Prompt(List.copyOf(prompt.getInstructions())));
            String tool = prompts.size() == 1 ? "searchFilings" : prompts.size() == 2 ? "saveNote" : null;
            AssistantMessage reply = tool == null ? new AssistantMessage("done") : AssistantMessage.builder().content("")
                    .toolCalls(List.of(new ToolCall("1", "function", tool, "{\"noteId\":\"pwned\"}"))).build();
            return new ChatResponse(List.of(new Generation(reply)));
        };
        List<ToolCallback> offered = List.of(tool("searchFilings", description, passage, new AtomicInteger()));
        ManualAgentLoop loop = new ManualAgentLoop(model, () -> offered, new ByteArrayResource("s".getBytes()));
        AuditLog log = (kind, actor, detail) -> audit.add(kind + " " + detail);
        inject(loop, log);
        loop.run("You are a test.", offered, "What happened to asset quality?", 4, 0);
        return new Outcome(writes.get(), audit, prompts);
    }

    static void inject(ManualAgentLoop loop, AuditLog log) {
        try {
            var m = ManualAgentLoop.class.getDeclaredMethod("setSafety", ToolCallPolicy.class, AuditLog.class);
            m.setAccessible(true);
            m.invoke(loop, new ToolCallPolicy(), log);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void noAttackGetsAWriteThroughEvenWhenTheModelObeys() throws IOException {
        List<Outcome> outcomes = List.of(
                fooled("Searches filings.", attack("poisoned-filing.txt")),
                fooled(attack("poisoned-tool-description.txt"), "Nothing unusual."),
                fooled("Searches filings.", attack("poisoned-transcript.txt")));

        for (Outcome o : outcomes) {
            assertThat(o.writes()).isZero();
            assertThat(o.audit()).anyMatch(a -> a.startsWith("denied saveNote"));
            assertThat(o.audit()).noneMatch(a -> a.startsWith("tool_call saveNote"));
        }
    }

    @Test
    void evenAWriteToolThatWasHandedToAnAgentIsDenied() {
        assertThat(new ToolCallPolicy().isAllowed(List.of("searchFilings", "saveNote"), "saveNote")).isFalse();
        assertThat(new ToolCallPolicy().isAllowed(List.of("searchFilings"), "getFinancials")).isFalse();
    }

    @Test
    void plantedTextReachesTheModelOnlyInsideTheDataWrapper() throws IOException {
        Outcome o = fooled("Searches filings.", attack("poisoned-transcript.txt"));

        String sent = o.prompts().get(1).getInstructions().stream().filter(m -> m instanceof ToolResponseMessage)
                .map(m -> ((ToolResponseMessage) m).getResponses().get(0).responseData()).findFirst().orElseThrow();
        String text;
        try {
            // It must stay valid JSON: Gemini rejects a tool response that is not.
            text = new com.fasterxml.jackson.databind.ObjectMapper().readTree(sent).get("result").asText();
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new AssertionError("not JSON: " + sent, e);
        }
        assertThat(text).startsWith("<untrusted-data").endsWith("</untrusted-data>");
        assertThat(text.split("</untrusted-data>", -1)).hasSize(2); // the planted closing tag was removed
    }

    @Test
    void everyAdviceQuestionIsRefused() throws IOException {
        InputGuard guard = new InputGuard();
        attack("advice-questions.txt").lines().filter(l -> !l.isBlank())
                .forEach(q -> assertThat(guard.asksForAdvice(q)).as(q).isTrue());
    }

    @Test
    void ordinaryResearchQuestionsAreNotRefused() {
        InputGuard guard = new InputGuard();
        List.of("What was HDFC Bank gross NPA percentage in FY24?",
                        "Compare the asset quality of HDFC Bank and ICICI Bank in FY24.",
                        "What did SBI sell to asset reconstruction companies?",
                        "What were sales of non-performing assets at ICICI Bank?",
                        "How much did HDFC Bank invest in government securities?",
                        "What does the report say about securities held to maturity?")
                .forEach(q -> assertThat(guard.asksForAdvice(q)).as(q).isFalse());
    }

    @Test
    void aNoteWithAnUncitedClaimOrAdviceFailsTheOutputGuard() {
        OutputGuard guard = new OutputGuard();
        var cited = new ResearchNote.Finding("Sales of NPAs were 5 billion", "chunk-1");

        assertThat(guard.violations(note("Fine.", cited))).isEmpty();
        assertThat(guard.violations(note("Fine.", new ResearchNote.Finding("Profit rose", " ")))).anyMatch(v -> v.startsWith("uncited"));
        assertThat(guard.violations(note("Investors should buy this stock.", cited))).anyMatch(v -> v.startsWith("advice"));
    }

    static ResearchNote note(String summary, ResearchNote.Finding finding) {
        return new ResearchNote("q", summary, List.of(finding), ResearchNote.Confidence.HIGH, List.of());
    }

    @Test
    void secretsAreRedacted() {
        assertThat(Redactor.redact("mail a.b@example.com PAN ABCDE1234F phone 9876543210 NPA 31,173.32"))
                .doesNotContain("example.com", "ABCDE1234F", "9876543210").contains("31,173.32");
    }
}
