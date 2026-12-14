package dev.lakshya.analystdesk.agents;

import dev.lakshya.analystdesk.agents.AgentResult.Claim;
import dev.lakshya.analystdesk.agents.AgentResult.Confidence;
import dev.lakshya.analystdesk.agents.AgentResult.Status;
import dev.lakshya.analystdesk.agents.AgentResult.Usage;
import dev.lakshya.analystdesk.llm.StructuredCaller;
import dev.lakshya.analystdesk.llm.StructuredOutputFailed;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.ToolCallback;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * One narrow agent: the Phase 2 loop, run with this specialist's prompt and ONLY its allowed tools, then turned
 * into a typed AgentResult. The same class serves every specialist; the AgentSpec is what makes them differ.
 */
public class SpecialistAgent implements Agent {

    private static final Logger log = LoggerFactory.getLogger(SpecialistAgent.class);
    /** "NEEDS(quant-analyst): the figures" or "NEEDS: something missing". Group 1 is the agent name, if given. */
    private static final Pattern NEEDS = Pattern.compile("(?is)^NEEDS(?:\\(\\s*([a-z0-9-]+)\\s*\\))?\\s*:\\s*(.*)$");

    /** What the model fills in when it formats its answer. The ids and usage are ours to set, not the model's. */
    public record Draft(@NotNull Status status, @Valid List<DraftClaim> claims, String needs) {
    }

    public record DraftClaim(@NotBlank String text, @NotNull List<String> citations, @NotNull Confidence confidence) {
    }

    private final AgentSpec spec;
    private final String prompt;
    private final ToolSource toolSource;
    private final ManualAgentLoop loop;
    private final StructuredCaller caller;
    private final int attempts;

    public SpecialistAgent(AgentSpec spec, String prompt, ToolSource toolSource, ManualAgentLoop loop,
                           StructuredCaller caller, int attempts) {
        this.spec = spec;
        this.prompt = prompt;
        this.toolSource = toolSource;
        this.loop = loop;
        this.caller = caller;
        this.attempts = attempts;
    }

    @Override
    public String name() {
        return spec.name();
    }

    public AgentSpec spec() {
        return spec;
    }

    @Override
    public AgentResult run(Task task) {
        // LESSON: least privilege. The source may offer every tool on the server; this agent is handed only the
        // ones its spec names. A tool that is not handed over does not exist as far as the model is concerned.
        List<ToolCallback> available = toolSource.tools();
        Set<String> offered = available.stream().map(t -> t.getToolDefinition().name()).collect(Collectors.toSet());
        List<String> missing = spec.allowedTools().stream().filter(t -> !offered.contains(t)).toList();
        if (!missing.isEmpty()) {
            // No model call is made: it would only be tempted to answer without the tool it needs.
            log.info("{} cannot run: tool(s) {} not available", name(), missing);
            return AgentResult.needs(task.id(), null, "Tool(s) not available to " + name() + ": " + missing
                    + ". Nothing can be answered without them (for example, no data has been ingested for them).",
                    new Usage(0, 0));
        }
        List<ToolCallback> allowed = available.stream()
                .filter(t -> spec.allowedTools().contains(t.getToolDefinition().name())).toList();

        LoopResult run;
        try {
            run = loop.run(prompt, allowed, render(task), spec.maxSteps(), spec.maxTokens());
        } catch (RuntimeException e) {
            // LESSON: a caller of a specialist gets a typed result even when the model call itself breaks (quota,
            // network). Otherwise the coordinator would have to catch exceptions as well as read statuses.
            return failedByModel(task, e);
        }
        Usage usage = new Usage(run.stepsUsed(), run.totalTokens());
        if (run.status() != LoopResult.Status.ANSWERED) {
            return AgentResult.failed(task.id(), "LIMIT_REACHED", run.message(), usage);
        }

        // LESSON: the agreed way for a specialist to say "this is not my job": a final answer that starts with
        // NEEDS(agent-name): or NEEDS:. Code reads it and returns a typed NEEDS naming who can help. The specialist
        // never calls another agent itself; the coordinator routes the handoff.
        String answer = run.answer() == null ? "" : run.answer().strip();
        Matcher needs = NEEDS.matcher(answer);
        if (needs.matches()) {
            return AgentResult.needs(task.id(), needs.group(1), needs.group(2).strip(), usage);
        }
        try {
            return toResult(task, answer, run.trace(), usage);
        } catch (RuntimeException e) {
            return failedByModel(task, e);
        }
    }

    private AgentResult failedByModel(Task task, RuntimeException e) {
        Throwable root = e;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        String m = String.valueOf(root.getMessage());
        log.warn("{}: model call failed: {}", name(), root.toString());
        return AgentResult.failed(task.id(), "MODEL_ERROR", m.length() > 200 ? m.substring(0, 200) : m, new Usage(0, 0));
    }

    private AgentResult toResult(Task task, String answer, List<LoopTrace.Entry> trace, Usage usage) {
        Draft draft;
        try {
            draft = caller.callTyped("""
                    Turn this analyst's answer into JSON. Do not add facts that are not in the answer.

                    Task: %s

                    Answer:
                    %s

                    Rules:
                    - status DONE if the answer addresses the task. status NEEDS (and fill "needs") if the answer says
                      something required is missing. For NEEDS, claims is an empty list.
                    - Each claim is ONE statement from the answer. Put the figure itself in the claim text (for
                      example "ICICI Bank gross NPA was 2.0%% in FY24"), not a description of it.
                    - citations: copy, exactly as written in the answer, the identifier(s) that support that claim: a
                      chunk id in square brackets (without the brackets), or a tool reference such as
                      getFinancials(HDFCBANK, GNPA_PCT, FY24). Copy the whole identifier, never shorten it. Never invent one.
                    - confidence HIGH if the claim is stated directly by its source, MEDIUM if it is a summary or an
                      inference from it, LOW if the source only partly supports it.
                    """.formatted(task.instruction(), answer), Draft.class, attempts);
        } catch (StructuredOutputFailed e) {
            return AgentResult.failed(task.id(), "BAD_OUTPUT", e.getMessage(), usage);
        }

        if (draft.status() == Status.NEEDS) {
            String needs = draft.needs() == null || draft.needs().isBlank() ? "Something required is missing." : draft.needs();
            return AgentResult.needs(task.id(), null, needs, usage);
        }
        if (draft.status() == Status.FAILED || draft.claims() == null) {
            return AgentResult.failed(task.id(), "BAD_OUTPUT", "The answer could not be turned into claims.", usage);
        }

        // LESSON: keep only claims whose citations a tool really produced. An invented citation is worse than none.
        List<Claim> kept = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        for (DraftClaim c : draft.claims()) {
            List<String> valid = c.citations().stream().filter(id -> Citations.valid(id, trace)).toList();
            if (valid.isEmpty()) {
                warnings.add("Dropped a claim with no valid citation: " + c.text());
                continue;
            }
            kept.add(new Claim(c.text(), valid, c.confidence()));
        }
        if (!warnings.isEmpty()) {
            log.warn("{}: {}", name(), warnings);
        }
        if (kept.isEmpty()) {
            return AgentResult.failed(task.id(), "UNCITED_CLAIMS",
                    "No claim had a citation that a tool returned, so nothing was reported.", usage);
        }
        return AgentResult.done(task.id(), kept, warnings, usage);
    }

    private static String render(Task task) {
        StringBuilder sb = new StringBuilder("Task: ").append(task.instruction());
        if (!task.inputs().isEmpty()) {
            sb.append("\n\nInputs:");
            task.inputs().forEach((k, v) -> sb.append("\n- ").append(k).append(": ").append(v));
        }
        return sb.toString();
    }
}
