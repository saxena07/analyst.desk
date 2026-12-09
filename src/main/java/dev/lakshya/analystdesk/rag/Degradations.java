package dev.lakshya.analystdesk.rag;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Counts the times a model-backed step (reranker, query rewriter) failed and the retriever carried on without it.
 * In production that is the right behaviour. In a benchmark it would silently measure the wrong thing, so the
 * benchmark reads this and refuses to trust a run that degraded.
 */
@Component
public class Degradations {

    private final AtomicInteger count = new AtomicInteger();

    void record() {
        count.incrementAndGet();
    }

    public int count() {
        return count.get();
    }

    public void reset() {
        count.set(0);
    }
}
