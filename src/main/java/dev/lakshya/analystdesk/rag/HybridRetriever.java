package dev.lakshya.analystdesk.rag;

import java.util.List;

/** Vector search plus keyword search, merged by rank. Vectors catch meaning; keywords catch exact terms. */
public class HybridRetriever implements Retriever {

    private final Retriever vector;
    private final ChunkStore store;
    private final int pool;
    private final boolean scopedFrequency;

    public HybridRetriever(Retriever vector, ChunkStore store, int pool) {
        this(vector, store, pool, true);
    }

    public HybridRetriever(Retriever vector, ChunkStore store, int pool, boolean scopedFrequency) {
        this.scopedFrequency = scopedFrequency;
        this.vector = vector;
        this.store = store;
        this.pool = pool;
    }

    @Override
    public List<CitedChunk> retrieve(String query, RetrievalFilter filter, int k) {
        int n = Math.max(pool, k);
        return RankFusion.fuse(List.of(vector.retrieve(query, filter, n), store.searchText(query, filter, n, scopedFrequency)), k);
    }
}
