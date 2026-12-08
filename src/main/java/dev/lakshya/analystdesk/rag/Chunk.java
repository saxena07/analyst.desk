package dev.lakshya.analystdesk.rag;

/** One piece of one page of one document. The metadata is what makes a citation possible. */
public record Chunk(String id, String company, String fiscalYear, String docType, int page, String text) {
}
