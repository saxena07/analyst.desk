package dev.lakshya.analystdesk.rag;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Component;

import java.util.List;

/** The dumb baseline: embed the question, take the k nearest chunks. Nothing else. */
@Component
public class VectorRetriever implements Retriever {

    private final EmbeddingModel embeddings;
    private final ChunkStore store;

    public VectorRetriever(EmbeddingModel embeddings, ChunkStore store) {
        this.embeddings = embeddings;
        this.store = store;
    }

    @Override
    public List<CitedChunk> retrieve(String query, RetrievalFilter filter, int k) {
        // LESSON: the query must be embedded by the SAME model as the chunks, or the vectors are not comparable.
        return store.search(embeddings.embed(query), filter, k);
    }
}
