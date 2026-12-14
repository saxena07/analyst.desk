package dev.lakshya.analystdesk.agents;

import dev.lakshya.analystdesk.llm.StructuredCaller;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** One agent with every read tool: what the multi-agent system has to beat to be worth its cost. */
@Component
public class SingleAgentBaseline {

    private static final String PROMPT = """
            You are an equity research analyst covering Indian banks. Answer the question with your tools. Get every
            figure from a tool and never calculate yourself. After each statement name its source: the tool call, such as
            (getFinancials(HDFCBANK, GNPA_PCT, FY24)), or the chunkId in square brackets. Be brief. Never recommend
            buying, selling or holding a security. If something is missing, say so on a last line starting with NEEDS:.""";

    private final Agent agent;

    public SingleAgentBaseline(ToolSource toolSource, ManualAgentLoop loop, StructuredCaller caller,
                               @Value("${analyst.structured.max-attempts}") int attempts) {
        AgentSpec spec = new AgentSpec("single-agent", "Does everything", "inline",
                List.of("getFinancials", "compareMetric", "computeCagr", "searchFilings"), 10, 100000);
        this.agent = new SpecialistAgent(spec, PROMPT, toolSource, loop, caller, attempts);
    }

    public AgentResult answer(String question) {
        return agent.run(new Task(UUID.randomUUID().toString(), question, Map.of()));
    }
}
