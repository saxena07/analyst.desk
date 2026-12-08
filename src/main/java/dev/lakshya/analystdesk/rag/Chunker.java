package dev.lakshya.analystdesk.rag;

import java.util.ArrayList;
import java.util.List;

/** Fixed-size windows with overlap, cut inside a single page so a chunk never straddles two page numbers. */
public final class Chunker {

    private Chunker() {
    }

    // LESSON: chunking is a retrieval decision. Too small and a chunk loses the context that makes it
    // meaningful; too large and the embedding becomes a blur of many topics, so nothing matches well.
    public static List<String> split(String pageText, int size, int overlap) {
        if (overlap >= size) {
            throw new IllegalArgumentException("overlap must be smaller than the chunk size");
        }
        String text = pageText.strip().replaceAll("[ \\t]+", " ").replaceAll("\\n{3,}", "\n\n");
        List<String> chunks = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + size, text.length());
            String piece = text.substring(start, end).strip();
            if (!piece.isEmpty()) {
                chunks.add(piece);
            }
            if (end == text.length()) {
                break;
            }
            start = end - overlap;
        }
        return chunks;
    }
}
