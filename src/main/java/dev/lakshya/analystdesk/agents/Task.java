package dev.lakshya.analystdesk.agents;

import jakarta.validation.constraints.NotBlank;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** One unit of work for one agent. `inputs` carries the specifics (company, fiscal year) the instruction refers to. */
public record Task(String id, @NotBlank String instruction, Map<String, String> inputs) {

    public Task {
        inputs = inputs == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(inputs)); // order is priority
    }
}
