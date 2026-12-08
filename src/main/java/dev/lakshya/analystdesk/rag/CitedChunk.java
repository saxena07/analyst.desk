package dev.lakshya.analystdesk.rag;

/** What retrieval hands to the model: the text, plus exactly where it came from. */
public record CitedChunk(String chunkId, String source, int page, String text, double score) {
}
