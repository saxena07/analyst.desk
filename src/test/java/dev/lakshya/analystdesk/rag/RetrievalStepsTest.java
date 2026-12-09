package dev.lakshya.analystdesk.rag;

import dev.lakshya.analystdesk.evals.RetrievalBenchmark;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The pieces of Phase 7 that need no database and no model. */
class RetrievalStepsTest {

    static CitedChunk chunk(String company, String fy, int page) {
        return new CitedChunk(company + "-" + fy + "-annual-report-p" + page + "-c1", company + " " + fy, page, "text " + page, 0.5);
    }

    /** Records the filter it was called with. */
    static class Spy implements Retriever {
        RetrievalFilter seen;
        List<CitedChunk> reply = List.of();

        @Override
        public List<CitedChunk> retrieve(String query, RetrievalFilter filter, int k) {
            seen = filter;
            return reply;
        }
    }

    @Test
    void filtersAreInferredFromTheQuestion() {
        Spy spy = new Spy();
        var filtered = new FilteredRetriever(spy);

        filtered.retrieve("What was HDFC Bank's gross NPA in FY24?", RetrievalFilter.none(), 5);
        assertThat(spy.seen).isEqualTo(new RetrievalFilter("HDFCBANK", "FY24", null));

        filtered.retrieve("How did State Bank of India do in fiscal 2023?", RetrievalFilter.none(), 5);
        assertThat(spy.seen).isEqualTo(new RetrievalFilter("SBIN", "FY23", null));
    }

    @Test
    void noFilterIsInventedWhenTheQuestionIsAmbiguous() {
        Spy spy = new Spy();
        var filtered = new FilteredRetriever(spy);

        filtered.retrieve("Which bank has a mobile app with 30 million users?", RetrievalFilter.none(), 5);
        assertThat(spy.seen.isEmpty()).isTrue();

        filtered.retrieve("Compare SBI and ICICI Bank NPAs", RetrievalFilter.none(), 5); // two banks: a comparison
        assertThat(spy.seen.company()).isNull();

        filtered.retrieve("HDFC Bank FY23 versus FY24", RetrievalFilter.none(), 5); // two years
        assertThat(spy.seen.fiscalYear()).isNull();
        assertThat(spy.seen.company()).isEqualTo("HDFCBANK");
    }

    @Test
    void anExplicitFilterWinsOverTheQuestionText() {
        Spy spy = new Spy();
        new FilteredRetriever(spy).retrieve("HDFC Bank FY24", new RetrievalFilter("SBIN", "FY23", null), 5);
        assertThat(spy.seen).isEqualTo(new RetrievalFilter("SBIN", "FY23", null));
    }

    @Test
    void rankFusionRewardsAChunkThatBothSearchesLike() {
        var a = chunk("SBIN", "FY24", 1);
        var b = chunk("SBIN", "FY24", 2);
        var c = chunk("SBIN", "FY24", 3);
        // vector says a, b, c; keyword says b, c. b and c appear in both lists, a in only one, so a drops to last
        // even though the vector search put it first.
        var fused = RankFusion.fuse(List.of(List.of(a, b, c), List.of(b, c)), 3);
        assertThat(fused).extracting(CitedChunk::page).containsExactly(2, 3, 1);
    }

    @Test
    void theRerankerReordersTheShortlistAndTheOriginalOrderBreaksTies() {
        var shortlist = List.of(chunk("SBIN", "FY24", 1), chunk("SBIN", "FY24", 2), chunk("SBIN", "FY24", 3));
        Reranker favourPage3 = (q, cands, k) -> List.of(cands.get(2), cands.get(0)).subList(0, k);
        Degradations d = new Degradations();
        Retriever inner = (q, f, k) -> shortlist;

        var out = new RerankingRetriever(inner, favourPage3, 20, d).retrieve("q", RetrievalFilter.none(), 2);

        assertThat(out).extracting(CitedChunk::page).containsExactly(3, 1);
        assertThat(d.count()).isZero();
    }

    @Test
    void aFailingRerankerFallsBackToFirstStageOrderAndIsCounted() {
        var shortlist = List.of(chunk("SBIN", "FY24", 1), chunk("SBIN", "FY24", 2), chunk("SBIN", "FY24", 3));
        Reranker broken = (q, cands, k) -> {
            throw new IllegalStateException("429 rate limited");
        };
        Degradations d = new Degradations();

        var out = new RerankingRetriever((q, f, k) -> shortlist, broken, 20, d).retrieve("q", RetrievalFilter.none(), 2);

        assertThat(out).extracting(CitedChunk::page).containsExactly(1, 2);
        assertThat(d.count()).isEqualTo(1);
    }

    @Test
    void multiQueryKeepsTheOriginalQuestionAndSurvivesARewriterFailure() {
        List<String> asked = new ArrayList<>();
        Retriever inner = (q, f, k) -> {
            asked.add(q);
            return List.of(chunk("SBIN", "FY24", asked.size()));
        };
        Degradations d = new Degradations();
        QueryRewriter broken = new QueryRewriter(null, 1) {
            @Override
            public List<String> rewrite(String question) {
                throw new IllegalStateException("model down");
            }
        };

        var out = new MultiQueryRetriever(inner, broken, 20, d).retrieve("original", RetrievalFilter.none(), 5);

        assertThat(asked).containsExactly("original");
        assertThat(out).hasSize(1);
        assertThat(d.count()).isEqualTo(1);
    }

    @Test
    void theBenchmarkCountsAHitOnlyForTheRightBankYearAndPage() {
        var q = new RetrievalBenchmark.Question("Q", "q", "SBIN", "FY24", List.of(3, 32), List.of());
        assertThat(RetrievalBenchmark.firstRelevantRankForTest(q, List.of(chunk("ICICIBANK", "FY24", 3), chunk("SBIN", "FY24", 9), chunk("SBIN", "FY24", 32)))).isEqualTo(3);
        assertThat(RetrievalBenchmark.firstRelevantRankForTest(q, List.of(chunk("SBIN", "FY23", 3)))).isZero();
    }
}
