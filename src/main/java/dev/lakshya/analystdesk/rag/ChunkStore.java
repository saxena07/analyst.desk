package dev.lakshya.analystdesk.rag;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Chunks and their embeddings in Postgres (pgvector). Plain SQL on purpose: the table is easy to inspect
 * with psql, and Phase 7 adds a full-text column to the same table.
 */
@Component
public class ChunkStore {

    private static final Logger log = LoggerFactory.getLogger(ChunkStore.class);
    private static final int EMBED_BATCH = 32;

    private final JdbcTemplate jdbc;
    private final EmbeddingModel embeddings;
    private final int dimensions;
    private volatile boolean schemaReady;

    public ChunkStore(JdbcTemplate jdbc, EmbeddingModel embeddings,
                      @Value("${analyst.rag.embedding-dimensions}") int dimensions) {
        this.jdbc = jdbc;
        this.embeddings = embeddings;
        this.dimensions = dimensions;
    }

    /** Created on first use rather than at startup, so the app and its tests start without a database. */
    private void ensureSchema() {
        if (schemaReady) {
            return;
        }
        jdbc.execute("CREATE EXTENSION IF NOT EXISTS vector");
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS chunks (
                    id          text PRIMARY KEY,
                    company     text NOT NULL,
                    fiscal_year text NOT NULL,
                    doc_type    text NOT NULL,
                    page        int  NOT NULL,
                    text        text NOT NULL,
                    embedding   vector(%d) NOT NULL
                )""".formatted(dimensions));
        jdbc.execute("CREATE INDEX IF NOT EXISTS chunks_embedding_idx ON chunks USING hnsw (embedding vector_cosine_ops)");
        jdbc.execute("CREATE INDEX IF NOT EXISTS chunks_company_idx ON chunks (company, fiscal_year)");
        schemaReady = true;
    }

    /** Replaces everything stored for this document, so ingesting twice does not duplicate chunks. */
    public int replaceDocument(String company, String fiscalYear, String docType, List<Chunk> chunks) {
        ensureSchema();
        // Embed first: if the embedding service fails, the old copy of the document is still intact.
        List<float[]> vectors = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i += EMBED_BATCH) {
            List<String> batch = chunks.subList(i, Math.min(i + EMBED_BATCH, chunks.size())).stream().map(Chunk::text).toList();
            vectors.addAll(embeddings.embed(batch));
            log.info("Embedded {}/{} chunks of {} {} {}", Math.min(i + EMBED_BATCH, chunks.size()), chunks.size(),
                    company, fiscalYear, docType);
        }
        jdbc.update("DELETE FROM chunks WHERE company = ? AND fiscal_year = ? AND doc_type = ?", company, fiscalYear, docType);
        List<Object[]> rows = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            Chunk c = chunks.get(i);
            rows.add(new Object[]{c.id(), c.company(), c.fiscalYear(), c.docType(), c.page(), c.text(), literal(vectors.get(i))});
        }
        jdbc.batchUpdate("INSERT INTO chunks (id, company, fiscal_year, doc_type, page, text, embedding) VALUES (?,?,?,?,?,?,?::vector)", rows);
        return chunks.size();
    }

    /** Top-k by cosine distance. score = 1 - distance, so higher is more similar. */
    public List<CitedChunk> search(float[] queryVector, RetrievalFilter filter, int k) {
        ensureSchema();
        String where = filter.company() == null ? "" : "WHERE company = ?";
        String sql = "SELECT id, company, fiscal_year, doc_type, page, text, 1 - (embedding <=> ?::vector) AS score FROM chunks "
                + where + " ORDER BY embedding <=> ?::vector LIMIT ?";
        String v = literal(queryVector);
        Object[] args = filter.company() == null ? new Object[]{v, v, k} : new Object[]{v, filter.company(), v, k};
        return jdbc.query(sql, (rs, i) -> new CitedChunk(rs.getString("id"),
                rs.getString("company") + " " + rs.getString("fiscal_year") + " " + rs.getString("doc_type"),
                rs.getInt("page"), rs.getString("text"), rs.getDouble("score")), args);
    }

    public CitedChunk findById(String chunkId) {
        ensureSchema();
        return jdbc.query("SELECT id, company, fiscal_year, doc_type, page, text FROM chunks WHERE id = ?",
                (rs, i) -> new CitedChunk(rs.getString("id"),
                        rs.getString("company") + " " + rs.getString("fiscal_year") + " " + rs.getString("doc_type"),
                        rs.getInt("page"), rs.getString("text"), 1.0), chunkId).stream().findFirst().orElse(null);
    }

    public int count() {
        ensureSchema();
        Integer n = jdbc.queryForObject("SELECT count(*) FROM chunks", Integer.class);
        return n == null ? 0 : n;
    }

    private static String literal(float[] v) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < v.length; i++) {
            sb.append(i == 0 ? "" : ",").append(v[i]);
        }
        return sb.append(']').toString();
    }
}
