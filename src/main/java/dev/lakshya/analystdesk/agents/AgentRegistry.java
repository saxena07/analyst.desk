package dev.lakshya.analystdesk.agents;

import dev.lakshya.analystdesk.llm.StructuredCaller;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Builds one SpecialistAgent per spec file and lets callers find one by name. It does NOT choose between them. */
@Component
public class AgentRegistry implements AgentCatalog {

    private final Map<String, SpecialistAgent> agents = new LinkedHashMap<>();

    public AgentRegistry(AgentSpecs specs, ToolSource toolSource, ManualAgentLoop loop, @Lazy StructuredCaller caller,
                         @Value("${analyst.structured.max-attempts}") int attempts) {
        for (AgentSpec spec : specs.list()) {
            String prompt;
            try {
                prompt = new DefaultResourceLoader().getResource("classpath:" + spec.prompt())
                        .getContentAsString(StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException("Prompt " + spec.prompt() + " for agent " + spec.name() + " is missing", e);
            }
            agents.put(spec.name(), new SpecialistAgent(spec, prompt, toolSource, loop, caller, attempts));
        }
    }

    @Override
    public Optional<Agent> find(String name) {
        return Optional.ofNullable(agents.get(name));
    }

    @Override
    public List<AgentSpec> specs() {
        return agents.values().stream().map(SpecialistAgent::spec).toList();
    }
}
