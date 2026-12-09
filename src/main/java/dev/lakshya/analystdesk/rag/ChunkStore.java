package dev.lakshya.analystdesk.rag;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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
    private final Map<String, Long> docFreq = new ConcurrentHashMap<>();
    private final Map<String, Long> totals = new ConcurrentHashMap<>();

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
        // Phase 7: a generated tsvector column keeps keyword search in sync with the text automatically.
        jdbc.execute("ALTER TABLE chunks ADD COLUMN IF NOT EXISTS tsv tsvector GENERATED ALWAYS AS (to_tsvector('english', text)) STORED");
        jdbc.execute("CREATE INDEX IF NOT EXISTS chunks_tsv_idx ON chunks USING gin (tsv)");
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
        docFreq.clear();
        totals.clear();
        return chunks.size();
    }

    /** Top-k by cosine distance. score = 1 - distance, so higher is more similar. */
    public List<CitedChunk> search(float[] queryVector, RetrievalFilter filter, int k) {
        ensureSchema();
        String v = literal(queryVector);
        List<Object> args = new ArrayList<>();
        args.add(v);
        String where = where(filter, args);
        args.add(v);
        args.add(k);
        String sql = "SELECT id, company, fiscal_year, doc_type, page, text, 1 - (embedding <=> ?::vector) AS score FROM chunks "
                + where + " ORDER BY embedding <=> ?::vector LIMIT ?";
        return jdbc.query(sql, CITED, args.toArray());
    }

    /**
     * Keyword search (Postgres full text). Terms are OR-ed, ranked by ts_rank_cd.
     * Terms that appear in more than a quarter of all chunks (for example "bank") are dropped: they carry no
     * signal, and ts_rank has no inverse-document-frequency weighting of its own the way BM25 does.
     */
    public List<CitedChunk> searchText(String query, RetrievalFilter filter, int k) {
        return searchText(query, filter, k, true);
    }

    /** scopedFrequency=false reproduces the first, naive term filter (kept for the benchmark). */
    public List<CitedChunk> searchText(String query, RetrievalFilter filter, int k, boolean scopedFrequency) {
        ensureSchema();
        String tsQuery = textQuery(query, filter, scopedFrequency);
        if (tsQuery.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>();
        args.add(tsQuery);
        String where = where(filter, args);
        String sql = "SELECT id, company, fiscal_year, doc_type, page, text, ts_rank_cd(tsv, q) AS score "
                + "FROM chunks, to_tsquery('english', ?) q " + (where.isEmpty() ? "WHERE tsv @@ q" : where + " AND tsv @@ q")
                + " ORDER BY score DESC LIMIT ?";
        // the tsquery argument is first in the SQL text but the filter args come after it: keep that order
        args.add(k);
        return jdbc.query(sql, CITED, args.toArray());
    }

    private String textQuery(String query, RetrievalFilter filter, boolean scoped) {
        List<String> terms = Arrays.stream(query.toLowerCase().split("[^a-z0-9]+"))
                .filter(t -> t.length() >= 2).distinct().toList();
        // scoped=true: how common a term is WITHIN the filtered search space. Once the question's bank is a
        // filter, the bank's own name is in most of those chunks and tells us nothing. scoped=false is the
        // first, naive version (whole corpus), kept so the benchmark can show the difference.
        RetrievalFilter scope = scoped ? filter : RetrievalFilter.none();
        long total = total(scope);
        List<String> informative = terms.stream().filter(t -> documentFrequency(t, scope) <= 0.25 * total).toList();
        List<String> use = informative.isEmpty() ? terms : informative;
        return String.join(" | ", use);
    }

    private long documentFrequency(String term, RetrievalFilter scope) {
        return docFreq.computeIfAbsent(term + "#" + scope, t -> {
            List<Object> args = new ArrayList<>();
            args.add(term);
            String where = where(scope, args);
            Long n = jdbc.queryForObject("SELECT count(*) FROM chunks " + (where.isEmpty() ? "WHERE tsv @@ to_tsquery('english', ?)"
                    : where + " AND tsv @@ to_tsquery('english', ?)"), Long.class, scopedArgs(args, term, where.isEmpty()));
            return n == null ? 0L : n;
        });
    }

    /** The term is the first placeholder in the unfiltered SQL, and the last in the filtered one. */
    private static Object[] scopedArgs(List<Object> args, String term, boolean unfiltered) {
        if (unfiltered) {
            return new Object[]{term};
        }
        List<Object> ordered = new ArrayList<>(args.subList(1, args.size()));
        ordered.add(term);
        return ordered.toArray();
    }

    private long total(RetrievalFilter scope) {
        return totals.computeIfAbsent(scope.toString(), k -> {
            List<Object> args = new ArrayList<>();
            String where = where(scope, args);
            Long n = jdbc.queryForObject("SELECT count(*) FROM chunks " + where, Long.class, args.toArray());
            return n == null ? 0L : n;
        });
    }

    /** Builds "WHERE ..." for the filter and appends its arguments. Empty string when there is nothing to filter. */
    private static String where(RetrievalFilter f, List<Object> args) {
        List<String> parts = new ArrayList<>();
        if (f.company() != null) {
            parts.add("company = ?");
            args.add(f.company());
        }
        if (f.fiscalYear() != null) {
            parts.add("fiscal_year = ?");
            args.add(f.fiscalYear());
        }
        if (f.docType() != null) {
            parts.add("doc_type = ?");
            args.add(f.docType());
        }
        return parts.isEmpty() ? "" : "WHERE " + String.join(" AND ", parts);
    }

    private static final RowMapper<CitedChunk> CITED = (rs, i) -> new CitedChunk(rs.getString("id"),
            rs.getString("company") + " " + rs.getString("fiscal_year") + " " + rs.getString("doc_type"),
            rs.getInt("page"), rs.getString("text"), rs.getDouble("score"));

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
