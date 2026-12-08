package dev.lakshya.analystdesk.tools;

import dev.lakshya.analystdesk.rag.CitedChunk;
import dev.lakshya.analystdesk.rag.RetrievalFilter;
import dev.lakshya.analystdesk.rag.Retriever;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/** Read-only. Searches the ingested annual reports and returns text with its chunk id and page. */
@Component
public class SearchFilingsTool {

    private final Retriever retriever;
    private final int k;

    public SearchFilingsTool(Retriever retriever, @Value("${analyst.rag.top-k}") int k) {
        this.retriever = retriever;
        this.k = k;
    }

    @Tool(description = """
            Searches the text of ingested annual reports and returns the most relevant passages, each with a
            chunkId, the source document and the page number.
            Use this for what a bank SAID or explained: commentary, reasons, definitions, risks, outlook.
            Does NOT return reported metric values: use getFinancials for a number and computeCagr for growth.
            Every statement you take from a passage must end with its chunkId in square brackets.
            Returns ok=true with a list of passages (best first), or ok=false with an error code and a hint.""")
    public ToolResult searchFilings(
            @ToolParam(description = "What to look for, in plain words, for example 'reasons for slippages in FY24'") String query,
            @ToolParam(description = "Bank ticker such as HDFCBANK, ICICIBANK or SBIN. Leave empty to search all banks.", required = false) String company) {
        if (query == null || query.isBlank()) {
            return ToolResult.error("INVALID_INPUT", "query is empty", "Pass a short description of what to look for.");
        }
        String ticker = company == null || company.isBlank() ? null : company.strip().toUpperCase();
        List<CitedChunk> found = retriever.retrieve(query, new RetrievalFilter(ticker), k);
        if (found.isEmpty()) {
            return ToolResult.error("NOT_FOUND", "No passages found" + (ticker == null ? "" : " for " + ticker),
                    "Check the ticker, or search without a company. The documents may not be ingested yet.");
        }
        return ToolResult.ok(found);
    }
}
