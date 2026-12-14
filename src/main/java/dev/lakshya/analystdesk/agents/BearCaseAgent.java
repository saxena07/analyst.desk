package dev.lakshya.analystdesk.agents;

import dev.lakshya.analystdesk.llm.StructuredCaller;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Argues against the findings. LESSON: a fact-checker asks "is this claim true?", this asks "what is missing?".
 * Built here rather than from a spec file so the Planner can never assign it an ordinary step.
 */
@Component
public class BearCaseAgent {

    private static final String PROMPT = "llm/prompts/bear-case.v1.st";

    private final Agent agent;

    public BearCaseAgent(ToolSource toolSource, ManualAgentLoop loop, StructuredCaller caller,
                         @Value("${analyst.structured.max-attempts}") int attempts) {
        AgentSpec spec = new AgentSpec("bear-case-agent", "Challenges the thesis", PROMPT, List.of("searchFilings"), 4, 40000);
        try {
            String prompt = new DefaultResourceLoader().getResource("classpath:" + PROMPT)
                    .getContentAsString(StandardCharsets.UTF_8);
            this.agent = new SpecialistAgent(spec, prompt, toolSource, loop, caller, attempts);
        } catch (IOException e) {
            throw new UncheckedIOException("Prompt " + PROMPT + " is missing", e);
        }
    }

    /** Counter-claims with citations, as an ordinary AgentResult. */
    public AgentResult challenge(String question, String findings) {
        return agent.run(new Task("bear", "Challenge these findings for the question: " + question,
                Map.of("findings so far", findings)));
    }
}
