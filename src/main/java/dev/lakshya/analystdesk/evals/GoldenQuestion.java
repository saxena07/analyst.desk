package dev.lakshya.analystdesk.evals;

import java.util.List;

/** numbers must appear in the answer (within tolerance), keywords too; agents are those that should have worked. */
public record GoldenQuestion(String id, String category, String question, List<Double> numbers, double tolerance,
                             List<String> keywords, List<String> agents, int maxSteps) {
}
