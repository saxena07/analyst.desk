package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.AgentResult;
import dev.lakshya.analystdesk.agents.AgentResult.Claim;
import dev.lakshya.analystdesk.agents.AgentResult.Confidence;
import dev.lakshya.analystdesk.agents.AgentResult.Fact;
import dev.lakshya.analystdesk.agents.AgentResult.Usage;
import dev.lakshya.analystdesk.agents.BearCaseAgent;
import dev.lakshya.analystdesk.agents.FactChecker;
import dev.lakshya.analystdesk.agents.Task;
import dev.lakshya.analystdesk.agents.Writer;
import dev.lakshya.analystdesk.api.ResearchNote;
import dev.lakshya.analystdesk.coordinator.CoordinatorTest.FakeAgent;
import dev.lakshya.analystdesk.coordinator.CoordinatorTest.FakeCatalog;
import dev.lakshya.analystdesk.llm.StructuredCaller;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static dev.lakshya.analystdesk.coordinator.CoordinatorTest.step;
import static org.assertj.core.api.Assertions.assertThat;

class CritiqueLoopTest {

    static final String CITE = "getFinancials(HDFCBANK, GNPA_PCT, FY24)";
    static final String TOOL = "{\"ok\":true,\"data\":{\"company\":\"HDFCBANK\",\"metric\":\"GNPA_PCT\",\"fiscalYear\":\"FY24\",\"value\":1.24}}";

    static Claim figure(double value) {
        return new Claim("HDFC gross NPA was " + value + "% in FY24", List.of(CITE), Confidence.HIGH,
                new Fact("HDFCBANK", "GNPA_PCT", "FY24", value, "PERCENT"), Map.of(CITE, TOOL));
    }

    static AgentResult done(Task t, Claim... claims) {
        return AgentResult.done(t.id(), List.of(claims), List.of(), new Usage(1, 1));
    }

    /** Answers the checker with fixed judgements and the writer with a fixed summary. */
    static class FakeModel extends StructuredCaller {
        List<FactChecker.Judgement> judgements = List.of();
        List<Writer.Sentence> sentences = List.of();

        FakeModel() {
            super(null, null);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T callTyped(String prompt, Class<T> type, int maxAttempts) {
            return (T) (type == Writer.Summary.class ? new Writer.Summary(sentences) : new FactChecker.Judgements(judgements));
        }
    }

    static class FakeChecker extends FactChecker {
        FakeChecker(StructuredCaller caller) {
            super(caller, null, 1);
        }

        @Override
        protected String chunkText(String chunkId) {
            return "The bank opened 900 branches.";
        }
    }

    static class FakeBear extends BearCaseAgent {
        FakeBear() {
            super(() -> List.of(), null, null, 1);
        }

        @Override
        public AgentResult challenge(String question, String findings) {
            return AgentResult.done("bear", List.of(new Claim("Unsecured lending is a risk", List.of("chunk-9"), Confidence.MEDIUM)),
                    List.of(), new Usage(1, 1));
        }
    }

    static RunResult run(FakeAgent agent, FakeModel model, int rounds, Plan plan) {
        Clock clock = Clock.systemUTC();
        FakeCatalog catalog = new FakeCatalog(agent);
        BudgetGuard budget = new BudgetGuard(50, 1_000_000, 1000, clock);
        Dispatcher dispatcher = new Dispatcher(3, Duration.ofSeconds(5), clock);
        CritiqueLoop critique = new CritiqueLoop(catalog, dispatcher, budget, new ConflictDetector(), new FakeChecker(model),
                new FakeBear(), new Writer(model, 1), clock, rounds);
        return new ResearchDirector(catalog, new CoordinatorTest.FakePlanner(plan), new Router(catalog, 2), budget,
                new CoordinatorTest.FakeStore(), clock, dispatcher, new ConflictDetector(), critique,
                new MemoryRuns(), MemoryRuns.policy(), null, MemoryRuns.contexts()).run("q");
    }

    static Plan one() {
        return new Plan(List.of(step("s1", "quant-analyst")));
    }

    @Test
    void aWrongNumberIsRejectedSentBackAndCorrected() {
        FakeAgent quant = new FakeAgent("quant-analyst", t -> done(t, figure(t.id().equals("s1") ? 3.0 : 1.24)));
        FakeModel model = new FakeModel();
        model.judgements = List.of(new FactChecker.Judgement("b1", Verdict.Outcome.ACCEPTED, "stated"));

        RunResult r = run(quant, model, 2, one());

        assertThat(quant.tasks).hasSize(2);
        assertThat(quant.tasks.get(1).instruction()).contains("3.0").contains("the tool returned 1.24");
        assertThat(r.trace()).extracting(RunResult.TraceEntry::outcome).contains("REJECTED", "REVISED", "WRITTEN");
        assertThat(r.note().findings()).extracting(ResearchNote.Finding::claim).containsExactly("HDFC gross NPA was 1.24% in FY24");
        assertThat(r.note().bearCase()).extracting(ResearchNote.Finding::claim).containsExactly("Unsecured lending is a risk");
    }

    @Test
    void aClaimItsChunkDoesNotSupportNeverReachesTheNote() {
        FakeAgent quant = new FakeAgent("quant-analyst", t -> done(t, new Claim("Profit doubled", List.of("chunk-1"), Confidence.HIGH)));
        FakeModel model = new FakeModel();
        model.judgements = List.of(new FactChecker.Judgement("c1", Verdict.Outcome.UNSUPPORTED, "the passage is about branches"),
                new FactChecker.Judgement("c2", Verdict.Outcome.UNSUPPORTED, "still about branches"));

        RunResult r = run(quant, model, 2, one());

        assertThat(r.verdicts().get("c1").outcome()).isEqualTo(Verdict.Outcome.UNSUPPORTED);
        assertThat(r.note()).isNull();
    }

    @Test
    void revisionStopsAtTheRoundLimit() {
        FakeAgent quant = new FakeAgent("quant-analyst", t -> done(t, figure(3.0))); // never learns

        run(quant, new FakeModel(), 3, one());

        assertThat(quant.tasks).hasSize(3); // the first try and two revisions
    }

    @Test
    void aConflictIsSettledByTheSideThatPassesTheCheck() {
        FakeAgent quant = new FakeAgent("quant-analyst", t -> done(t, figure(t.id().equals("s2") ? 3.0 : 1.24)));

        RunResult r = run(quant, new FakeModel(), 1, new Plan(List.of(step("s1", "quant-analyst"), step("s2", "quant-analyst"))));

        assertThat(r.trace()).extracting(RunResult.TraceEntry::outcome).contains("RESOLVED");
        assertThat(r.note().findings()).extracting(ResearchNote.Finding::claim).containsExactly("HDFC gross NPA was 1.24% in FY24");
    }

    @Test
    void theWritersInventedNumberIsDropped() {
        FakeAgent quant = new FakeAgent("quant-analyst", t -> done(t, figure(1.24)));
        FakeModel model = new FakeModel();
        model.sentences = List.of(new Writer.Sentence("HDFC gross NPA was 1.24% in FY24.", List.of("c1")),
                new Writer.Sentence("It improved by 40%.", List.of("c1")),
                new Writer.Sentence("Buy the stock.", List.of()));

        RunResult r = run(quant, model, 1, one());

        assertThat(r.note().summary()).isEqualTo("HDFC gross NPA was 1.24% in FY24. [c1]");
    }
}
