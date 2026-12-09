package dev.lakshya.analystdesk.rag;

import dev.lakshya.analystdesk.llm.StructuredCaller;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/** Uses the chat model as a scorer: it reads the question and each candidate together and rates how well it answers. */
@Component
public class GeminiReranker implements Reranker {

    public record Score(@NotBlank String id, @Min(0) @Max(10) int score) {
    }

    public record Scores(@NotEmpty List<@Valid Score> scores) {
    }

    // @Lazy: the chat model resolves tool callbacks at startup, and searchFilings needs this class. Without
    // the proxy that is a cycle (chat model -> tools -> retriever -> reranker -> chat client -> chat model).
    private final StructuredCaller caller;
    private final int maxChars;
    private final int attempts;

    public GeminiReranker(@Lazy StructuredCaller caller, @Value("${analyst.rag.rerank-chars}") int maxChars,
                          @Value("${analyst.structured.max-attempts}") int attempts) {
        this.caller = caller;
        this.maxChars = maxChars;
        this.attempts = attempts;
    }

    @Override
    public List<CitedChunk> rerank(String query, List<CitedChunk> candidates, int k) {
        // LESSON: a reranker reads the question and the passage TOGETHER, which the embedding step never does.
        // That is why it can tell "mentions the topic" from "answers the question", and also why it is too slow
        // to run on every chunk: it only ever sees the shortlist.
        StringBuilder sb = new StringBuilder("""
                Rate how directly each passage answers the question, from 0 (irrelevant) to 10 (contains the exact answer).
                A passage that only mentions the topic, or answers about a different company or entity, scores low.
                Return every id exactly once.

                Question: %s

                Passages:
                """.formatted(query));
        for (CitedChunk c : candidates) {
            String text = c.text().length() > maxChars ? c.text().substring(0, maxChars) : c.text();
            sb.append("\n[").append(c.chunkId()).append("] (").append(c.source()).append(", page ").append(c.page()).append(")\n")
                    .append(text.replaceAll("\\s+", " ")).append("\n");
        }
        Scores result = caller.callTyped(sb.toString(), Scores.class, attempts);
        Map<String, Integer> byId = new HashMap<>();
        result.scores().forEach(s -> byId.put(s.id(), s.score()));
        // Stable: ties keep the order the first-stage search gave.
        return IntStream.range(0, candidates.size()).boxed()
                .sorted(Comparator.<Integer>comparingInt(i -> -byId.getOrDefault(candidates.get(i).chunkId(), 0)).thenComparingInt(i -> i))
                .limit(k)
                .map(i -> {
                    CitedChunk c = candidates.get(i);
                    return new CitedChunk(c.chunkId(), c.source(), c.page(), c.text(), byId.getOrDefault(c.chunkId(), 0) / 10.0);
                }).toList();
    }
}
