package dev.lakshya.analystdesk.evals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.lakshya.analystdesk.rag.CitedChunk;
import dev.lakshya.analystdesk.rag.Degradations;
import dev.lakshya.analystdesk.rag.RetrievalFilter;
import dev.lakshya.analystdesk.rag.Retriever;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Runs a Retriever over the labeled questions and scores it. */
@Component
public class RetrievalBenchmark {

    public record Question(String id, String question, String company, String fiscalYear,
                           List<Integer> relevantPages, List<String> tags) {
    }

    /** firstRank: 1-based rank of the first relevant chunk within the top k, or 0 if none was found. */
    public record Result(String step, double hitAtK, double mrr, double avgMillis, Map<String, Integer> firstRank, int degraded) {
    }

    private static final Pattern CHUNK_ID = Pattern.compile("^([^-]+)-(FY\\d{2})-.+-p(\\d+)-c\\d+$");

    private final ObjectMapper json = new ObjectMapper();
    private final Degradations degradations;

    public RetrievalBenchmark(Degradations degradations) {
        this.degradations = degradations;
    }

    public List<Question> load(Path file) {
        try {
            JsonNode root = json.readTree(file.toFile());
            List<Question> out = new ArrayList<>();
            for (JsonNode q : root.get("questions")) {
                List<Integer> pages = new ArrayList<>();
                q.get("relevantPages").forEach(p -> pages.add(p.asInt()));
                List<String> tags = new ArrayList<>();
                q.get("tags").forEach(t -> tags.add(t.asText()));
                out.add(new Question(q.get("id").asText(), q.get("question").asText(), q.get("company").asText(),
                        q.get("fiscalYear").asText(), pages, tags));
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public Result run(String step, Retriever retriever, List<Question> questions, int k) {
        degradations.reset();
        Map<String, Integer> ranks = new LinkedHashMap<>();
        double reciprocalSum = 0;
        int hits = 0;
        long totalNanos = 0;
        for (Question q : questions) {
            long t0 = System.nanoTime();
            // Deliberately no filter is passed: the retriever must work out what it needs from the question alone.
            List<CitedChunk> top = retriever.retrieve(q.question(), RetrievalFilter.none(), k);
            totalNanos += System.nanoTime() - t0;
            int rank = firstRelevantRank(q, top);
            ranks.put(q.id(), rank);
            if (rank > 0) {
                hits++;
                reciprocalSum += 1.0 / rank;
            }
        }
        int n = questions.size();
        return new Result(step, (double) hits / n, reciprocalSum / n, totalNanos / 1_000_000.0 / n, ranks, degradations.count());
    }

    /** A chunk is relevant when it comes from the labeled company and year and from one of the labeled pages. */
    public static int firstRelevantRankForTest(Question q, List<CitedChunk> top) {
        return firstRelevantRank(q, top);
    }

    static int firstRelevantRank(Question q, List<CitedChunk> top) {
        for (int i = 0; i < top.size(); i++) {
            Matcher m = CHUNK_ID.matcher(top.get(i).chunkId());
            if (m.matches() && m.group(1).equals(q.company()) && m.group(2).equals(q.fiscalYear())
                    && q.relevantPages().contains(Integer.parseInt(m.group(3)))) {
                return i + 1;
            }
        }
        return 0;
    }
}
