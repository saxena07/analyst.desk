package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.AgentCatalog;
import dev.lakshya.analystdesk.agents.AgentSpec;
import dev.lakshya.analystdesk.llm.StructuredCaller;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Question in, Plan out: one structured model call, then checks the model cannot be trusted to get right. */
@Component
public class Planner {

    private static final Logger log = LoggerFactory.getLogger(Planner.class);

    private final AgentCatalog catalog;
    private final StructuredCaller caller;
    private final int attempts;

    public Planner(AgentCatalog catalog, StructuredCaller caller, @Value("${analyst.structured.max-attempts}") int attempts) {
        this.catalog = catalog;
        this.caller = caller;
        this.attempts = attempts;
    }

    public Plan plan(String question) {
        StringBuilder specialists = new StringBuilder();
        for (AgentSpec s : catalog.specs()) {
            specialists.append("- ").append(s.name()).append(": ").append(s.description())
                    .append(" (tools: ").append(String.join(", ", s.allowedTools())).append(")\n");
        }
        String base = """
                You are the planner for an equity research team covering Indian banks. Break the question into steps,
                each done by ONE specialist. The specialists:
                %s
                Rules:
                - At most 8 steps. Give each step an id: s1, s2, s3 and so on.
                - agent must be exactly one of the specialist names above.
                - instruction must stand alone: name the bank, the fiscal year and exactly what to find. The specialist
                  sees nothing else except the results of the steps you list in dependsOn.
                - Use quant-analyst for every figure, trend and comparison of numbers. Use filing-analyst for what the
                  annual reports say (reasons, commentary, risks). Use transcript-analyst for management tone and guidance.
                - One bank per step. A comparison of two banks is one step per bank, plus a quant step for the comparison.
                - dependsOn lists the ids of earlier steps whose results this step needs. Use [] if none.
                - Do not add a step that writes a conclusion; a later stage does that.

                Question: """.formatted(specialists) + question;

        String feedback = "";
        List<String> problems = List.of();
        for (int attempt = 1; attempt <= 2; attempt++) {
            log.info("Planning, attempt {}: asking the model, specialists available: {}", attempt,
                    catalog.specs().stream().map(AgentSpec::name).toList());
            Plan plan = caller.callTyped(base + feedback, Plan.class, attempts);
            problems = problems(plan, catalog.specs().stream().map(AgentSpec::name).toList());
            if (problems.isEmpty()) {
                log.info("Plan attempt {} passed the checks (agent names, unique ids, backward dependencies)", attempt);
                return plan;
            }
            log.warn("Plan attempt {} was invalid: {}", attempt, problems);
            feedback = "\n\nYour last plan was invalid: " + String.join("; ", problems) + ". Return a corrected plan.";
        }
        throw new PlanInvalid("The planner could not produce a valid plan: " + String.join("; ", problems));
    }

    /** What the schema cannot check: real agent names, unique ids, and dependencies that point backwards only. */
    static List<String> problems(Plan plan, List<String> agentNames) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (PlanStep step : plan.steps()) {
            if (!agentNames.contains(step.agent())) {
                out.add("step " + step.id() + " uses unknown agent '" + step.agent() + "' (use one of " + agentNames + ")");
            }
            for (String dep : step.dependsOn()) {
                if (!seen.contains(dep)) {
                    out.add("step " + step.id() + " depends on '" + dep + "', which is not an earlier step");
                }
            }
            if (!seen.add(step.id())) {
                out.add("step id " + step.id() + " is used twice");
            }
        }
        return out;
    }
}
