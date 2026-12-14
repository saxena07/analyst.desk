package dev.lakshya.analystdesk.agents;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

// LESSON: a typed result, not free text. The coordinator (Phase 9) will read this, and code can branch on
// `status` where it could not branch on a paragraph.
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AgentResult(
        String taskId,
        Status status,
        List<Claim> claims,
        String needs,
        String needsFrom,         // which specialist can supply the need (e.g. quant-analyst), or null if none can
        ErrorInfo error,
        Usage usage,
        List<String> warnings) {

    /** DONE: answered. NEEDS: cannot do it with my tools or my role; says what is missing. FAILED: something broke. */
    public enum Status { DONE, NEEDS, FAILED }

    public enum Confidence { HIGH, MEDIUM, LOW }

    /** One statement and the evidence it rests on. A claim without a valid citation never leaves the agent. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Claim(String text, List<String> citations, Confidence confidence, Fact fact,
                        @JsonIgnore Map<String, String> evidence) {

        public Claim {
            evidence = evidence == null ? Map.of() : Map.copyOf(evidence);
        }

        public Claim(String text, List<String> citations, Confidence confidence, Fact fact) {
            this(text, citations, confidence, fact, null);
        }

        public Claim(String text, List<String> citations, Confidence confidence) {
            this(text, citations, confidence, null, null);
        }
    }

    /** The figure inside a claim, as separate fields so code can compare claims. All optional. */
    public record Fact(String company, String metric, String period, Double value, String unit) {
    }

    public record ErrorInfo(String code, String message) {
    }

    /** steps and tokens are those of the tool-using loop. The one formatting call afterwards is not counted. */
    public record Usage(int steps, int tokens) {
    }

    public static AgentResult done(String taskId, List<Claim> claims, List<String> warnings, Usage usage) {
        return new AgentResult(taskId, Status.DONE, claims, null, null, null, usage, warnings);
    }

    /** needsFrom names the specialist that can supply the need, or is null when no specialist can (missing data). */
    public static AgentResult needs(String taskId, String needsFrom, String needs, Usage usage) {
        return needs(taskId, needsFrom, needs, List.of(), List.of(), usage);
    }

    /** NEEDS can still carry what WAS found: one missing figure must not throw away the others. */
    public static AgentResult needs(String taskId, String needsFrom, String needs, List<Claim> claims,
                                    List<String> warnings, Usage usage) {
        return new AgentResult(taskId, Status.NEEDS, claims, needs, needsFrom, null, usage, warnings);
    }

    public static AgentResult failed(String taskId, String code, String message, Usage usage) {
        return new AgentResult(taskId, Status.FAILED, List.of(), null, null, new ErrorInfo(code, message), usage, List.of());
    }
}
