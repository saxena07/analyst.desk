package dev.lakshya.analystdesk.coordinator;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/** One unit of work: which specialist, what to do, and which earlier steps must be done first. */
public record PlanStep(@NotBlank String id, @NotBlank String agent, @NotBlank String instruction,
                       @NotNull List<String> dependsOn) {

    public PlanStep {
        dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
    }
}
