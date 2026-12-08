package dev.lakshya.analystdesk.rag;

/** Phase 6 filters by company only. Phase 7 adds more. A null company means all companies. */
public record RetrievalFilter(String company) {
    public static RetrievalFilter none() {
        return new RetrievalFilter(null);
    }
}
