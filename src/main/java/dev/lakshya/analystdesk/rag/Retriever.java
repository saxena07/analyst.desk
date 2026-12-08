package dev.lakshya.analystdesk.rag;

import java.util.List;

public interface Retriever {

    // LESSON: the Retriever interface is the seam Phase 7 will improve.
    // Keep the baseline dumb on purpose, so the improvement is measurable.
    List<CitedChunk> retrieve(String query, RetrievalFilter filter, int k);
}
