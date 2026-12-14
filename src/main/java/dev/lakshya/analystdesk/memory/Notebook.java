package dev.lakshya.analystdesk.memory;

import dev.lakshya.analystdesk.tools.NoteStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Saved notes in pgvector. LESSON: unlike the filings (documents we ingested and can cite), this is what the
 * system itself concluded before. It is background for a later run, not evidence.
 */
@Primary
@Component
public class Notebook implements NoteStore, NoteMemory {

    private static final Logger log = LoggerFactory.getLogger(Notebook.class);
    private static final int EMBED_CHARS = 4000;

    private final JdbcTemplate jdbc;
    private final EmbeddingModel embeddings;
    private final double minSimilarity;
    private volatile boolean schemaReady;

    public Notebook(JdbcTemplate jdbc, EmbeddingModel embeddings,
                    @Value("${analyst.memory.min-similarity}") double minSimilarity) {
        this.jdbc = jdbc;
        this.embeddings = embeddings;
        this.minSimilarity = minSimilarity;
    }

    private void ensureSchema() {
        if (!schemaReady) {
            jdbc.execute("CREATE EXTENSION IF NOT EXISTS vector");
            jdbc.execute("""
                    CREATE TABLE IF NOT EXISTS notes (
                        note_id   text PRIMARY KEY,
                        title     text NOT NULL,
                        body      text NOT NULL,
                        embedding vector(768) NOT NULL
                    )""");
            schemaReady = true;
        }
    }

    @Override
    public Optional<Note> find(String noteId) {
        ensureSchema();
        return jdbc.query("SELECT note_id, title, body FROM notes WHERE note_id = ?",
                (rs, i) -> new Note(rs.getString(1), rs.getString(2), rs.getString(3)), noteId).stream().findFirst();
    }

    @Override
    public void put(Note note) {
        ensureSchema();
        jdbc.update("INSERT INTO notes (note_id, title, body, embedding) VALUES (?, ?, ?, ?::vector) "
                        + "ON CONFLICT (note_id) DO NOTHING",
                note.noteId(), note.title(), note.text(), vector(note.title() + "\n" + note.text()));
    }

    @Override
    public List<Recalled> recall(String question, int limit) {
        try {
            ensureSchema();
            String v = vector(question);
            return jdbc.query("SELECT note_id, title, body, 1 - (embedding <=> ?::vector) AS sim FROM notes "
                            + "ORDER BY embedding <=> ?::vector LIMIT ?",
                    (rs, i) -> new Recalled(rs.getString(1), rs.getString(2), rs.getString(3), rs.getDouble(4)), v, v, limit)
                    .stream().filter(r -> r.similarity() >= minSimilarity).toList();
        } catch (RuntimeException e) {
            log.warn("Could not search the notebook: {}", e.toString()); // memory is a help, never a requirement
            return List.of();
        }
    }

    private String vector(String text) {
        return Arrays.toString(embeddings.embed(text.length() > EMBED_CHARS ? text.substring(0, EMBED_CHARS) : text));
    }
}
