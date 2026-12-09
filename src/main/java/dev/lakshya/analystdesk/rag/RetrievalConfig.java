package dev.lakshya.analystdesk.rag;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.LinkedHashMap;
import java.util.Map;

@Configuration
public class RetrievalConfig {

    /** Every step, cumulative: each one adds a single technique to the one before it. */
    public static final class Steps extends LinkedHashMap<String, Retriever> {
    }

    // LESSON: decorators let you stack improvements and measure each one.
    @Bean
    Steps retrievalSteps(EmbeddingModel embeddings, ChunkStore store, Reranker reranker, QueryRewriter rewriter,
                         Degradations degradations, @Value("${analyst.rag.candidates}") int candidates) {
        Retriever baseline = new VectorRetriever(embeddings, store);
        Retriever hybrid = new HybridRetriever(baseline, store, candidates);
        Steps steps = new Steps();
        steps.put("baseline", baseline);
        steps.put("+filters", new FilteredRetriever(baseline));
        // v1: terms judged common/rare across the whole corpus. Kept as its own row to show why v2 exists.
        steps.put("+hybrid-v1", new FilteredRetriever(new HybridRetriever(baseline, store, candidates, false)));
        steps.put("+hybrid", new FilteredRetriever(hybrid));
        steps.put("+rerank", new FilteredRetriever(new RerankingRetriever(hybrid, reranker, candidates, degradations)));
        steps.put("+rewrite", new FilteredRetriever(new RerankingRetriever(
                new MultiQueryRetriever(hybrid, rewriter, candidates, degradations), reranker, candidates, degradations)));
        return steps;
    }

    /** The Retriever the agent's searchFilings tool uses. Chosen by analyst.rag.retriever, from measured results. */
    @Bean
    Retriever retriever(Steps steps, @Value("${analyst.rag.retriever}") String name) {
        Retriever chosen = steps.get(name);
        if (chosen == null) {
            throw new IllegalStateException("analyst.rag.retriever must be one of " + steps.keySet() + " but was " + name);
        }
        return chosen;
    }
}
