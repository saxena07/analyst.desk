package dev.lakshya.analystdesk.coordinator;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * What the model proposes up front. LESSON: the plan is a proposal. It says what SHOULD be done. The Blackboard
 * says what HAS happened, and the two differ the moment a step fails or a NEEDS adds work.
 */
public record Plan(@NotEmpty @Size(max = 8) List<@Valid PlanStep> steps) {
}
