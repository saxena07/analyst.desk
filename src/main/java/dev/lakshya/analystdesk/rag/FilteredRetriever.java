package dev.lakshya.analystdesk.rag;

import java.util.List;

/**
 * Fills in a missing company / fiscal-year filter from the words of the question, then passes the resolved
 * filter down. It sits outermost so that every step below it searches the right shelf.
 */
public class FilteredRetriever implements Retriever {

    private final Retriever inner;

    public FilteredRetriever(Retriever inner) {
        this.inner = inner;
    }

    @Override
    public List<CitedChunk> retrieve(String query, RetrievalFilter filter, int k) {
        // LESSON: a filter is the cheapest improvement there is. It removes whole classes of wrong answers
        // (the wrong bank, the wrong year) before any ranking happens. An explicit filter always wins.
        String company = filter.company() != null ? filter.company() : CompanyAliases.company(query);
        String year = filter.fiscalYear() != null ? filter.fiscalYear() : CompanyAliases.fiscalYear(query);
        return inner.retrieve(query, new RetrievalFilter(company, year, filter.docType()), k);
    }
}
