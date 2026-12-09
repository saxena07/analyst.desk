package dev.lakshya.analystdesk.rag;

import java.util.List;

public interface Reranker {

    /** Returns the k best candidates for the query, best first. */
    List<CitedChunk> rerank(String query, List<CitedChunk> candidates, int k);
}
