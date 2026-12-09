package dev.lakshya.analystdesk.agents;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads every agents/specs/*.yml on the classpath. Adding a specialist's spec file is how one is declared. */
@Component
public class AgentSpecs {

    private final Map<String, AgentSpec> byName = new LinkedHashMap<>();

    public AgentSpecs() {
        try {
            Resource[] files = new PathMatchingResourcePatternResolver().getResources("classpath:agents/specs/*.yml");
            java.util.Arrays.sort(files, java.util.Comparator.comparing(Resource::getFilename));
            for (Resource file : files) {
                AgentSpec spec = parse(file);
                if (byName.put(spec.name(), spec) != null) {
                    throw new IllegalStateException("Two agent specs are named " + spec.name());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public Map<String, AgentSpec> all() {
        return Map.copyOf(byName);
    }

    public List<AgentSpec> list() {
        return new ArrayList<>(byName.values());
    }

    @SuppressWarnings("unchecked")
    static AgentSpec parse(Resource file) throws IOException {
        try (InputStream in = file.getInputStream()) {
            Map<String, Object> m = new Yaml().load(in);
            return new AgentSpec(
                    (String) m.get("name"),
                    (String) m.get("description"),
                    (String) m.get("prompt"),
                    (List<String>) m.get("allowedTools"),
                    ((Number) m.getOrDefault("maxSteps", 5)).intValue(),
                    ((Number) m.getOrDefault("maxTokens", 0)).intValue());
        }
    }
}
