package dev.lakshya.analystdesk.agents;

import dev.lakshya.analystdesk.agents.AgentResult.Claim;
import dev.lakshya.analystdesk.agents.AgentResult.Confidence;
import dev.lakshya.analystdesk.api.ResearchNote;
import dev.lakshya.analystdesk.llm.StructuredCaller;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns accepted claims into the final note. It has no tools. LESSON: it is only given accepted claims, and code
 * builds the findings and bear case itself, so the model writes nothing but the summary, which code then checks.
 */
@Component
public class Writer {

    public record Sentence(@NotBlank String text, @NotNull List<String> claimIds) {
    }

    public record Summary(@NotNull List<@Valid Sentence> sentences) {
    }

    private static final Logger log = LoggerFactory.getLogger(Writer.class);
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:\\.\\d+)?");
    /** Years are labels, not figures. */
    private static final Pattern YEAR = Pattern.compile("(?i)\\bFY\\s?\\d{2,4}\\b|\\b(19|20)\\d{2}\\b");

    private final StructuredCaller caller;
    private final int attempts;

    public Writer(StructuredCaller caller, @Value("${analyst.structured.max-attempts}") int attempts) {
        this.caller = caller;
        this.attempts = attempts;
    }

    public ResearchNote write(String question, Map<String, Claim> accepted, List<Claim> bear, List<String> disputed) {
        StringBuilder list = new StringBuilder();
        accepted.forEach((id, c) -> list.append(id).append(": ").append(c.text()).append('\n'));
        String summary = "";
        try {
            Summary draft = caller.callTyped("""
                    Write a short summary (at most 5 sentences) answering the question, using ONLY the claims below. Give
                    for each sentence the ids of the claims it rests on. Do not add facts or numbers, do not calculate,
                    and do not recommend buying, selling or holding any security.

                    Question: %s

                    Claims:
                    %s""".formatted(question, list), Summary.class, attempts);
            summary = supported(draft, accepted);
        } catch (RuntimeException e) {
            log.warn("Writer could not write a summary: {}", e.toString());
        }
        if (summary.isBlank()) {
            summary = "No summary could be written; see the findings.";
        }
        if (!disputed.isEmpty()) {
            summary += " Unresolved disagreements: " + String.join("; ", disputed) + ".";
        }
        ResearchNote.Confidence confidence = accepted.values().stream().allMatch(c -> c.confidence() == Confidence.HIGH)
                && disputed.isEmpty() ? ResearchNote.Confidence.HIGH : ResearchNote.Confidence.MEDIUM;
        return new ResearchNote(question, summary, findings(List.copyOf(accepted.values())), confidence, findings(bear));
    }

    /** Drops any sentence that cites no accepted claim, or states a number its claims do not contain. */
    private static String supported(Summary draft, Map<String, Claim> accepted) {
        List<String> kept = new ArrayList<>();
        for (Sentence s : draft.sentences()) {
            List<String> ids = s.claimIds().stream().filter(accepted::containsKey).toList();
            StringBuilder source = new StringBuilder();
            ids.forEach(id -> source.append(accepted.get(id).text()).append(' '));
            if (ids.isEmpty() || !numbers(source.toString()).containsAll(numbers(s.text()))) {
                log.warn("Writer sentence dropped, not backed by its claims: {}", s.text());
                continue;
            }
            kept.add(s.text() + " [" + String.join(", ", ids) + "]");
        }
        return String.join(" ", kept);
    }

    private static List<String> numbers(String text) {
        Matcher m = NUMBER.matcher(YEAR.matcher(text.replace(",", "")).replaceAll(" "));
        List<String> out = new ArrayList<>();
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }

    private static List<ResearchNote.Finding> findings(List<Claim> claims) {
        return claims.stream().map(c -> new ResearchNote.Finding(c.text(), String.join(", ", c.citations()))).toList();
    }
}
