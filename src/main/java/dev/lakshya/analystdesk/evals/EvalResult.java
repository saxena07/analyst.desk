package dev.lakshya.analystdesk.evals;

/** faithfulness is null when there was nothing to judge. error is set when the run broke: that is not a wrong answer. */
public record EvalResult(String questionId, String category, String systemVersion, String promptVersion, boolean answerCorrect,
                         Double faithfulness, boolean trajectoryOk, int steps, long tokens, long latencyMillis,
                         String answer, String error) {
}
