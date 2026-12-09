package dev.lakshya.analystdesk.rag;

/** Metadata filter. A null field means "do not filter on this". */
public record RetrievalFilter(String company, String fiscalYear, String docType) {

    public RetrievalFilter(String company) {
        this(company, null, null);
    }

    public static RetrievalFilter none() {
        return new RetrievalFilter(null, null, null);
    }

    public boolean isEmpty() {
        return company == null && fiscalYear == null && docType == null;
    }
}
