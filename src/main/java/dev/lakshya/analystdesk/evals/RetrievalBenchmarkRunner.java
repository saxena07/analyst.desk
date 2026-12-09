package dev.lakshya.analystdesk.evals;

import dev.lakshya.analystdesk.rag.RetrievalConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs every retrieval step over the test set, prints a markdown report, and exits. Off by default:
 *   ./mvnw spring-boot:run -Dspring-boot.run.arguments=--analyst.evals.retrieval.run=true
 * Needs Postgres (with the documents ingested), Ollama, and a Gemini key (for the rerank and rewrite steps).
 */
@Component
@ConditionalOnProperty(name = "analyst.evals.retrieval.run", havingValue = "true")
public class RetrievalBenchmarkRunner implements ApplicationRunner {

    private final RetrievalBenchmark benchmark;
    private final RetrievalConfig.Steps steps;
    private final ApplicationContext context;
    private final Path questionFile;
    private final int k;
    private final String onlySteps;

    public RetrievalBenchmarkRunner(RetrievalBenchmark benchmark, RetrievalConfig.Steps steps, ApplicationContext context,
                                    @Value("${analyst.evals.retrieval-set}") Path questionFile, @Value("${analyst.rag.top-k}") int k,
                                    @Value("${analyst.evals.retrieval.steps:}") String onlySteps) {
        this.benchmark = benchmark;
        this.steps = steps;
        this.context = context;
        this.questionFile = questionFile;
        this.k = k;
        this.onlySteps = onlySteps;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<RetrievalBenchmark.Question> questions = benchmark.load(questionFile);
        // Warm up the embedding model so the first step is not charged for loading it.
        steps.get("baseline").retrieve("warm up", dev.lakshya.analystdesk.rag.RetrievalFilter.none(), 1);

        List<RetrievalBenchmark.Result> results = new ArrayList<>();
        java.util.Set<String> wanted = onlySteps.isBlank() ? steps.keySet() : java.util.Set.of(onlySteps.split(","));
        steps.forEach((name, retriever) -> {
            if (wanted.contains(name)) {
                results.add(benchmark.run(name, retriever, questions, k));
            }
        });

        // Pool recall: is the right page anywhere in the first-stage shortlist (top 20)? A reranker can only
        // reorder what it is given, so this is its ceiling. Only the cheap steps (no model calls) are measured.
        System.out.println("\n=== POOL RECALL (hit@20, no model calls) ===\n");
        for (String name : List.of("baseline", "+filters", "+hybrid-v1", "+hybrid")) {
            var r = benchmark.run(name, steps.get(name), questions, 20);
            var missed = r.firstRank().entrySet().stream().filter(e -> e.getValue() == 0).map(java.util.Map.Entry::getKey).toList();
            System.out.printf("%s: hit@20 = %.2f, MRR@20 = %.3f, missed: %s%n", name, r.hitAtK(), r.mrr(), missed);
        }

        System.out.println("\n=== RETRIEVAL BENCHMARK (" + questions.size() + " questions, k=" + k + ") ===\n");
        System.out.println("| Step | hit@" + k + " | MRR | avg latency (ms) | degraded calls |");
        System.out.println("|---|---|---|---|---|");
        for (var r : results) {
            System.out.printf("| %s | %.2f | %.3f | %.0f | %d |%n", r.step(), r.hitAtK(), r.mrr(), r.avgMillis(), r.degraded());
        }
        System.out.println("\nRank of the first relevant chunk (0 = not in top " + k + "):\n");
        StringBuilder head = new StringBuilder("| Q | tags |");
        StringBuilder sep = new StringBuilder("|---|---|");
        for (var r : results) {
            head.append(' ').append(r.step()).append(" |");
            sep.append("---|");
        }
        System.out.println(head);
        System.out.println(sep);
        for (var q : questions) {
            StringBuilder row = new StringBuilder("| " + q.id() + " | " + String.join(", ", q.tags()) + " |");
            for (var r : results) {
                row.append(' ').append(r.firstRank().get(q.id())).append(" |");
            }
            System.out.println(row);
        }
        System.out.flush();
        System.exit(SpringApplication.exit(context));
    }
}
