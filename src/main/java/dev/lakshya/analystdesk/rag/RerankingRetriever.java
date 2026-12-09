package dev.lakshya.analystdesk.rag;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/** Fetches a wide shortlist (default 20) from the retriever below, then keeps the k the reranker likes best. */
public class RerankingRetriever implements Retriever {

    private static final Logger log = LoggerFactory.getLogger(RerankingRetriever.class);

    private final Retriever inner;
    private final Reranker reranker;
    private final int candidates;
    private final Degradations degradations;

    public RerankingRetriever(Retriever inner, Reranker reranker, int candidates, Degradations degradations) {
        this.inner = inner;
        this.reranker = reranker;
        this.candidates = candidates;
        this.degradations = degradations;
    }

    @Override
    public List<CitedChunk> retrieve(String query, RetrievalFilter filter, int k) {
        List<CitedChunk> shortlist = inner.retrieve(query, filter, Math.max(candidates, k));
        if (shortlist.size() <= 1) {
            return shortlist;
        }
        try {
            return reranker.rerank(query, shortlist, k);
        } catch (RuntimeException e) {
            // A failed reranker must not break search: fall back to the first-stage order. It is counted, though.
            degradations.record();
            log.warn("Reranker failed, using first-stage order: {}", e.toString());
            return shortlist.stream().limit(k).toList();
        }
    }
}
