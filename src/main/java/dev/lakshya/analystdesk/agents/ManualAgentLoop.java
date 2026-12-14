package dev.lakshya.analystdesk.agents;

import dev.lakshya.analystdesk.memory.TokenCounter;
import dev.lakshya.analystdesk.safety.AuditLog;
import dev.lakshya.analystdesk.safety.Redactor;
import dev.lakshya.analystdesk.safety.ToolCallPolicy;
import dev.lakshya.analystdesk.safety.UntrustedContent;
import dev.lakshya.analystdesk.tools.ToolResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

@Component
public class ManualAgentLoop {

    private static final Logger log = LoggerFactory.getLogger(ManualAgentLoop.class);

    private final ChatModel chatModel;
    private final ToolSource toolSource;
    private final String systemPrompt;

    /** The cap on one model call's input. Older tool results are cleared to stay under it. */
    @Value("${analyst.context.max-call-tokens:12000}")
    private int maxCallTokens = 12000;

    private ToolCallPolicy policy = new ToolCallPolicy();
    private AuditLog audit = AuditLog.NONE;

    @Autowired
    void setSafety(ToolCallPolicy policy, AuditLog audit) {
        this.policy = policy;
        this.audit = audit;
    }

    public ManualAgentLoop(ChatModel chatModel, ToolSource toolSource,
                           @Value("classpath:llm/prompts/agent-loop.v3.st") Resource systemPrompt) {
        this.chatModel = chatModel;
        this.toolSource = toolSource;
        try {
            this.systemPrompt = systemPrompt.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // LESSON: this is the whole agent. Everything else is decoration.
    public LoopResult run(String question, int maxSteps) {
        // LESSON: ask the source what tools exist, once per run. If the tools are remote this is a network call.
        long d0 = System.nanoTime();
        List<ToolCallback> tools = toolSource.tools();
        return loop(systemPrompt, tools, millisSince(d0), question, maxSteps, 0);
    }

    /**
     * The same loop for a specialist: its own system prompt, only the tools it was given, and a token budget
     * (0 = no budget). The caller decides which tools; the loop cannot reach any others.
     */
    public LoopResult run(String prompt, List<ToolCallback> tools, String question, int maxSteps, int maxTokens) {
        return loop(prompt, tools, 0, question, maxSteps, maxTokens);
    }

    private LoopResult loop(String prompt, List<ToolCallback> tools, long discoveryMillis, String question,
                            int maxSteps, int maxTokens) {
        log.info("Loop start: maxSteps={}, maxTokens={}, question=\"{}\"", maxSteps, maxTokens, Redactor.redact(question));
        LoopTrace trace = new LoopTrace();
        List<Message> messages = new ArrayList<>(List.of(
                new SystemMessage(prompt + UntrustedContent.RULE), new UserMessage(question)));
        List<String> allowed = tools.stream().map(t -> t.getToolDefinition().name()).toList();
        audit.record("prompt", "agent-loop", question);

        trace.recordDiscovery(tools, discoveryMillis);
        log.info("Tools available: {} ({} ms)", tools.stream().map(t -> t.getToolDefinition().name()).toList(), discoveryMillis);

        // LESSON: the tools are described to the model, but automatic execution is OFF.
        // Without this line the framework would run the loop for us and hide it.
        GoogleGenAiChatOptions options = GoogleGenAiChatOptions.builder()
                .toolCallbacks(tools)
                .internalToolExecutionEnabled(false)
                .build();

        int tokens = 0;
        for (int step = 1; step <= maxSteps; step++) {
            int size = clearOldResults(messages);
            log.info("Step {}: context about {} tokens (cap {})", step, size, maxCallTokens);
            long t0 = System.nanoTime();
            ChatResponse response = chatModel.call(new Prompt(messages, options));
            AssistantMessage reply = response.getResult().getOutput();
            messages.add(reply);
            tokens += tokensOf(response);
            trace.recordModelTurn(step, reply, millisSince(t0));
            log.info("Step {}/{}: model replied in {} ms ({})", step, maxSteps, millisSince(t0),
                    reply.hasToolCalls() ? reply.getToolCalls().size() + " tool call(s)" : "final answer");

            // LESSON: "no tool calls" is the signal that the model is finished.
            if (!reply.hasToolCalls()) {
                log.info("Loop answered after {} step(s)", step);
                return LoopResult.answered(reply.getText(), step, tokens, trace);
            }

            // LESSON: a token budget is a second cap, next to the step cap. Steps do not tell you the cost:
            // every turn re-sends the whole conversation, so a few long tool results can cost more than many short ones.
            if (maxTokens > 0 && tokens > maxTokens) {
                log.warn("Loop stopped at the token budget ({} > {})", tokens, maxTokens);
                return LoopResult.stoppedAtTokenBudget(step, tokens, maxTokens, trace);
            }

            // LESSON: the model only ASKS. Our code decides whether and how to run each tool,
            // which is where later phases add policy, approval and audit.
            List<ToolResponse> responses = new ArrayList<>();
            for (ToolCall call : reply.getToolCalls()) {
                long t1 = System.nanoTime();
                // LESSON: the check runs in our code, before the tool runs, whatever the model was persuaded to ask for.
                String result;
                if (policy.isAllowed(allowed, call.name())) {
                    audit.record("tool_call", "agent-loop", call.name() + " " + call.arguments());
                    result = ToolSource.execute(tools, call);
                    audit.record("tool_result", call.name(), result);
                } else {
                    log.warn("Denied tool call {}", call.name());
                    audit.record("denied", "agent-loop", call.name() + " " + call.arguments());
                    result = ToolResult.error("NOT_ALLOWED", call.name() + " is not available to this agent",
                            "Use only the tools you were given: " + allowed).json();
                }
                trace.recordToolCall(step, call, result, millisSince(t1));
                log.info("Step {}: tool {}({}) -> {} chars", step, call.name(), Redactor.redact(call.arguments()), result.length());
                log.debug("Tool result: {}", Redactor.redact(result));
                // The trace keeps the raw result (citations are checked against it); the model gets it labelled as data.
                responses.add(new ToolResponse(call.id(), call.name(), UntrustedContent.wrapAsJson(call.name(), result)));
            }
            messages.add(ToolResponseMessage.builder().responses(responses).build());
        }
        // LESSON: without a cap, a confused model can loop forever and spend money.
        log.warn("Loop stopped at the step limit ({}) without a final answer", maxSteps);
        return LoopResult.stoppedAtLimit(maxSteps, tokens, trace);
    }

    // LESSON: every turn re-sends the whole conversation, so old tool output is paid for again and again. Once
    // the model has read a result, it can be replaced by a stub. The newest one stays. Citations are unaffected:
    // they are checked against the trace, not against this conversation.
    private int clearOldResults(List<Message> messages) {
        int size = estimate(messages);
        int newest = -1;
        for (int i = 0; i < messages.size(); i++) {
            if (messages.get(i) instanceof ToolResponseMessage) {
                newest = i;
            }
        }
        for (int i = 0; i < newest && size > maxCallTokens; i++) {
            if (messages.get(i) instanceof ToolResponseMessage old) {
                messages.set(i, ToolResponseMessage.builder().responses(old.getResponses().stream()
                        .map(r -> new ToolResponse(r.id(), r.name(),
                                UntrustedContent.json("[cleared to save space; call the tool again if needed]")))
                        .toList()).build());
                size = estimate(messages);
            }
        }
        return size;
    }

    private static int estimate(List<Message> messages) {
        int total = 0;
        for (Message m : messages) {
            total += m instanceof ToolResponseMessage t
                    ? t.getResponses().stream().mapToInt(r -> TokenCounter.estimate(r.responseData())).sum()
                    : TokenCounter.estimate(m.getText());
        }
        return total;
    }

    private static int tokensOf(ChatResponse response) {
        var metadata = response.getMetadata();
        var usage = metadata == null ? null : metadata.getUsage();
        Integer total = usage == null ? null : usage.getTotalTokens();
        return total == null ? 0 : total;
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
