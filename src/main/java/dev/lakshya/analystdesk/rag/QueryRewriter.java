package dev.lakshya.analystdesk.rag;

import dev.lakshya.analystdesk.llm.StructuredCaller;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.List;

/** Rewrites a question into a few differently worded search queries. */
@Component
public class QueryRewriter {

    public record Rewrites(@NotEmpty @Size(max = 4) List<String> queries) {
    }

    // @Lazy: the chat model resolves tool callbacks at startup, and searchFilings needs this class. Without
    // the proxy that is a cycle (chat model -> tools -> retriever -> reranker -> chat client -> chat model).
    private final StructuredCaller caller;
    private final int attempts;

    public QueryRewriter(@Lazy StructuredCaller caller, @Value("${analyst.structured.max-attempts}") int attempts) {
        this.caller = caller;
        this.attempts = attempts;
    }

    public List<String> rewrite(String question) {
        // LESSON: the user's words are often not the document's words. Expanding abbreviations and adding
        // synonyms lets the keyword and vector searches each find text the original wording would miss.
        Rewrites r = caller.callTyped("""
                Rewrite this question about an Indian bank's annual report into 2 or 3 different search queries.
                Spell out abbreviations (for example GNPA means gross non-performing assets, NIM means net interest margin,
                PCR means provision coverage ratio, CET1 means common equity tier 1), and use the wording a bank would
                use in its report. Keep the bank name and fiscal year if the question has them. Each query must stand alone.

                Question: %s""".formatted(question), Rewrites.class, attempts);
        return r.queries();
    }
}
