package dev.lakshya.analystdesk.rag;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/** Runs the original question and its rewrites through the retriever below, and merges the lists by rank. */
public class MultiQueryRetriever implements Retriever {

    private static final Logger log = LoggerFactory.getLogger(MultiQueryRetriever.class);

    private final Retriever inner;
    private final QueryRewriter rewriter;
    private final int pool;
    private final Degradations degradations;

    public MultiQueryRetriever(Retriever inner, QueryRewriter rewriter, int pool, Degradations degradations) {
        this.inner = inner;
        this.rewriter = rewriter;
        this.pool = pool;
        this.degradations = degradations;
    }

    @Override
    public List<CitedChunk> retrieve(String query, RetrievalFilter filter, int k) {
        List<String> queries = new ArrayList<>(List.of(query)); // the original always stays in
        try {
            rewriter.rewrite(query).stream().filter(q -> !q.isBlank() && !q.equals(query)).forEach(queries::add);
        } catch (RuntimeException e) {
            degradations.record();
            log.warn("Query rewriting failed, using the original question only: {}", e.toString());
        }
        int n = Math.max(pool, k);
        List<List<CitedChunk>> lists = queries.stream().map(q -> inner.retrieve(q, filter, n)).toList();
        return RankFusion.fuse(lists, Math.max(n, k));
    }
}
