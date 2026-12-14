package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.Agent;
import dev.lakshya.analystdesk.agents.AgentCatalog;
import dev.lakshya.analystdesk.agents.AgentResult;
import dev.lakshya.analystdesk.agents.AgentResult.Claim;
import dev.lakshya.analystdesk.agents.AgentResult.Confidence;
import dev.lakshya.analystdesk.agents.AgentResult.Usage;
import dev.lakshya.analystdesk.agents.AgentSpec;
import dev.lakshya.analystdesk.agents.Task;
import dev.lakshya.analystdesk.coordinator.Blackboard.StepStatus;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

class CoordinatorTest {

    /** A specialist whose answer is a function of the task. Records every task it was given. */
    static class FakeAgent implements Agent {
        final String name;
        final Function<Task, AgentResult> script;
        final List<Task> tasks = new java.util.concurrent.CopyOnWriteArrayList<>();

        FakeAgent(String name, Function<Task, AgentResult> script) {
            this.name = name;
            this.script = script;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public AgentResult run(Task task) {
            tasks.add(task);
            return script.apply(task);
        }
    }

    static class FakeCatalog implements AgentCatalog {
        final Map<String, Agent> agents = new HashMap<>();

        FakeCatalog(Agent... all) {
            Arrays.stream(all).forEach(a -> agents.put(a.name(), a));
        }

        @Override
        public Optional<Agent> find(String name) {
            return Optional.ofNullable(agents.get(name));
        }

        @Override
        public List<AgentSpec> specs() {
            return agents.keySet().stream().map(n -> new AgentSpec(n, "d", "p", List.of("t"), 3, 0)).toList();
        }
    }

    static class FakeStore implements RunStore {
        final List<Blackboard.Snapshot> saved = new ArrayList<>();

        @Override
        public void save(Blackboard.Snapshot s) {
            saved.add(s);
        }

        @Override
        public Optional<String> find(String runId) {
            return Optional.empty();
        }
    }

    static class FakePlanner extends Planner {
        final Plan plan;

        FakePlanner(Plan plan) {
            super(null, null, 1);
            this.plan = plan;
        }

        @Override
        public Plan plan(String question) {
            return plan;
        }
    }

    static class MutableClock extends Clock {
        long now = 0;

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(now);
        }
    }

    static PlanStep step(String id, String agent, String... deps) {
        return new PlanStep(id, agent, "do " + id, List.of(deps));
    }

    static AgentResult done(Task t, String text) {
        return AgentResult.done(t.id(), List.of(new Claim(text, List.of("cite-" + t.id()), Confidence.HIGH)), List.of(), new Usage(1, 100));
    }

    static AgentResult needs(Task t, String from, String what) {
        return AgentResult.needs(t.id(), from, what, new Usage(1, 100));
    }

    static ResearchDirector director(FakeCatalog catalog, Plan plan, BudgetGuard budget, FakeStore store, int maxHandoffs, Clock clock) {
        return new ResearchDirector(catalog, new FakePlanner(plan), new Router(catalog, maxHandoffs), budget, store, clock,
                new Dispatcher(3, java.time.Duration.ofSeconds(5), clock), new ConflictDetector(), new NoCritique(),
                new MemoryRuns(), MemoryRuns.policy(), null, MemoryRuns.contexts());
    }

    static BudgetGuard roomy(Clock clock) {
        return new BudgetGuard(50, 1_000_000, 1000, clock);
    }

    @Test
    void runsEveryStepInOrderAndPassesOnlyDependencyResultsToTheNextSpecialist() {
        FakeAgent quant = new FakeAgent("quant-analyst", t -> done(t, "GNPA was 3.0%"));
        FakeAgent filing = new FakeAgent("filing-analyst", t -> done(t, "Slippages rose"));
        Plan plan = new Plan(List.of(step("s1", "quant-analyst"), step("s2", "filing-analyst"), step("s3", "filing-analyst", "s1")));
        Clock clock = new MutableClock();

        RunResult r = director(new FakeCatalog(quant, filing), plan, roomy(clock), new FakeStore(), 2, clock).run("q");

        assertThat(r.status()).isEqualTo(RunResult.Status.COMPLETE);
        assertThat(r.claims()).hasSize(3);
        assertThat(r.trace()).extracting(RunResult.TraceEntry::stepId).containsExactly("s1", "s2", "s3");
        // s2 depends on nothing, so it sees no earlier results; s3 depends on s1 only, so it sees s1's claim and not s2's
        assertThat(filing.tasks.get(0).inputs()).isEmpty();
        assertThat(filing.tasks.get(1).inputs().get("results of earlier steps")).contains("GNPA was 3.0%").doesNotContain("Slippages rose");
    }

    @Test
    void aNeedsFromTheFilingAnalystBecomesANewQuantStepInTheTrace() {
        FakeAgent filing = new FakeAgent("filing-analyst", t -> needs(t, "quant-analyst", "CAGR of HDFC gross NPA FY22 to FY24"));
        FakeAgent quant = new FakeAgent("quant-analyst", t -> done(t, "CAGR was 12%"));
        Clock clock = new MutableClock();

        RunResult r = director(new FakeCatalog(filing, quant), new Plan(List.of(step("s1", "filing-analyst"))), roomy(clock),
                new FakeStore(), 2, clock).run("q");

        assertThat(r.status()).isEqualTo(RunResult.Status.COMPLETE);
        assertThat(r.trace()).extracting(RunResult.TraceEntry::outcome).containsExactly("HANDOFF", "DONE");
        assertThat(r.trace().get(1).agent()).isEqualTo("quant-analyst");
        assertThat(r.steps()).extracting(Blackboard.StepState::status).containsExactly(StepStatus.HANDED_OFF, StepStatus.DONE);
        assertThat(quant.tasks.get(0).instruction()).contains("CAGR of HDFC gross NPA").contains("do s1");
        assertThat(r.claims()).hasSize(1);
    }

    @Test
    void aStepWhoseDependencyWasHandedOffWaitsForTheHandoffToFinish() {
        FakeAgent filing = new FakeAgent("filing-analyst", t -> t.id().equals("s1") ? needs(t, "quant-analyst", "the figures") : done(t, "uses figures"));
        FakeAgent quant = new FakeAgent("quant-analyst", t -> done(t, "figure is 3.0"));
        Plan plan = new Plan(List.of(step("s1", "filing-analyst"), step("s2", "filing-analyst", "s1")));
        Clock clock = new MutableClock();

        RunResult r = director(new FakeCatalog(filing, quant), plan, roomy(clock), new FakeStore(), 2, clock).run("q");

        assertThat(r.trace()).extracting(RunResult.TraceEntry::stepId).containsExactly("s1", "s3", "s2");
        assertThat(filing.tasks.get(1).inputs().get("results of earlier steps")).contains("figure is 3.0");
    }

    @Test
    void aNeedIsNeverHandedBackEvenWhenItIsReworded() {
        // Each asks the other, in different words every time, so matching the text would not catch it.
        FakeAgent filing = new FakeAgent("filing-analyst", t -> needs(t, "quant-analyst", "figure, asked by " + t.id()));
        FakeAgent quant = new FakeAgent("quant-analyst", t -> needs(t, "filing-analyst", "text, asked by " + t.id()));
        Clock clock = new MutableClock();

        RunResult r = director(new FakeCatalog(filing, quant), new Plan(List.of(step("s1", "filing-analyst"))), roomy(clock),
                new FakeStore(), 2, clock).run("q");

        assertThat(r.status()).isEqualTo(RunResult.Status.COMPLETE);
        assertThat(filing.tasks.size() + quant.tasks.size()).isEqualTo(2);
        assertThat(r.openNeeds()).extracting(Blackboard.OpenNeed::reason).singleElement().asString().contains("cannot hand it back");
    }

    @Test
    void theSameNeedFromSeparateStepsIsHandedOffAtMostTwice() {
        FakeAgent filing = new FakeAgent("filing-analyst", t -> needs(t, "quant-analyst", "A"));
        FakeAgent quant = new FakeAgent("quant-analyst", t -> done(t, "x"));
        Plan plan = new Plan(List.of(step("s1", "filing-analyst"), step("s2", "filing-analyst"), step("s3", "filing-analyst")));
        Clock clock = new MutableClock();

        RunResult r = director(new FakeCatalog(filing, quant), plan, roomy(clock), new FakeStore(), 2, clock).run("q");

        assertThat(quant.tasks).hasSize(2);
        assertThat(r.openNeeds()).extracting(Blackboard.OpenNeed::reason).singleElement().asString()
                .contains("already handed").contains("2 times");
    }

    @Test
    void aNeedNobodyCanSupplyIsRecordedAsOpenNotRetried() {
        FakeAgent transcript = new FakeAgent("transcript-analyst", t -> AgentResult.needs(t.id(), null, "no transcripts ingested", new Usage(0, 0)));
        FakeAgent quant = new FakeAgent("quant-analyst", t -> done(t, "x"));
        Clock clock = new MutableClock();

        RunResult r = director(new FakeCatalog(transcript, quant), new Plan(List.of(step("s1", "transcript-analyst"), step("s2", "quant-analyst"))),
                roomy(clock), new FakeStore(), 2, clock).run("q");

        assertThat(r.status()).isEqualTo(RunResult.Status.COMPLETE);
        assertThat(transcript.tasks).hasSize(1);
        assertThat(r.openNeeds()).extracting(Blackboard.OpenNeed::need).containsExactly("no transcripts ingested");
        assertThat(r.claims()).hasSize(1);
    }

    @Test
    void whatWasFoundIsKeptAndPassedOnEvenWhenSomethingIsMissing() {
        FakeAgent quant = new FakeAgent("quant-analyst", t -> t.id().equals("s1")
                ? AgentResult.needs(t.id(), null, "the rupee amount",
                        List.of(new Claim("GNPA was 1.24%", List.of("c"), Confidence.HIGH)), List.of(), new Usage(1, 100))
                : done(t, "compared"));
        Plan plan = new Plan(List.of(step("s1", "quant-analyst"), step("s2", "quant-analyst", "s1")));
        Clock clock = new MutableClock();

        RunResult r = director(new FakeCatalog(quant), plan, roomy(clock), new FakeStore(), 2, clock).run("q");

        assertThat(r.steps()).extracting(Blackboard.StepState::status).containsExactly(StepStatus.PARTIAL, StepStatus.DONE);
        assertThat(r.claims()).hasSize(2);
        assertThat(r.openNeeds()).extracting(Blackboard.OpenNeed::need).containsExactly("the rupee amount");
        assertThat(quant.tasks.get(1).inputs().get("results of earlier steps")).contains("GNPA was 1.24%");
    }

    @Test
    void findingsSurviveAHandoffThatLeadsNowhere() {
        FakeAgent quant = new FakeAgent("quant-analyst", t -> t.id().equals("s1")
                ? AgentResult.needs(t.id(), "filing-analyst", "the rupee amount",
                        List.of(new Claim("GNPA was 1.24%", List.of("c"), Confidence.HIGH)), List.of(), new Usage(1, 100))
                : done(t, "compared"));
        FakeAgent filing = new FakeAgent("filing-analyst", t -> AgentResult.failed(t.id(), "MODEL_ERROR", "429", null));
        Plan plan = new Plan(List.of(step("s1", "quant-analyst"), step("s2", "quant-analyst", "s1")));
        Clock clock = new MutableClock();

        RunResult r = director(new FakeCatalog(quant, filing), plan, roomy(clock), new FakeStore(), 2, clock).run("q");

        assertThat(r.trace()).extracting(RunResult.TraceEntry::stepId).containsExactly("s1", "s3", "s2");
        assertThat(quant.tasks.get(1).inputs().get("results of earlier steps")).contains("GNPA was 1.24%");
    }

    @Test
    void aTightBudgetReturnsPartialAndListsTheStepsThatNeverRan() {
        FakeAgent quant = new FakeAgent("quant-analyst", t -> done(t, "x"));
        Plan plan = new Plan(List.of(step("s1", "quant-analyst"), step("s2", "quant-analyst"), step("s3", "quant-analyst")));
        Clock clock = new MutableClock();

        RunResult r = director(new FakeCatalog(quant), plan, new BudgetGuard(1, 1_000_000, 1000, clock), new FakeStore(), 2, clock).run("q");

        assertThat(r.status()).isEqualTo(RunResult.Status.PARTIAL);
        assertThat(r.reason()).contains("step budget");
        assertThat(r.unfinished()).containsExactly("s2", "s3");
        assertThat(r.claims()).hasSize(1);
        assertThat(r.trace().get(r.trace().size() - 1).outcome()).isEqualTo("BUDGET");
    }

    @Test
    void theTokenBudgetAndTheTimeBudgetStopARunToo() {
        FakeAgent quant = new FakeAgent("quant-analyst", t -> done(t, "x")); // 100 tokens each
        Plan plan = new Plan(List.of(step("s1", "quant-analyst"), step("s2", "quant-analyst", "s1")));
        MutableClock clock = new MutableClock();

        RunResult byTokens = director(new FakeCatalog(quant), plan, new BudgetGuard(50, 100, 1000, clock), new FakeStore(), 2, clock).run("q");
        assertThat(byTokens.status()).isEqualTo(RunResult.Status.PARTIAL);
        assertThat(byTokens.reason()).contains("token budget");

        FakeAgent slow = new FakeAgent("quant-analyst", t -> {
            clock.now += 61_000;
            return done(t, "x");
        });
        RunResult byTime = director(new FakeCatalog(slow), plan, new BudgetGuard(50, 1_000_000, 60, clock), new FakeStore(), 2, clock).run("q");
        assertThat(byTime.status()).isEqualTo(RunResult.Status.PARTIAL);
        assertThat(byTime.reason()).contains("time budget");
        assertThat(byTime.unfinished()).containsExactly("s2");
    }

    @Test
    void aStepWhoseDependencyFailedIsSkippedNotRun() {
        FakeAgent quant = new FakeAgent("quant-analyst", t -> t.id().equals("s1")
                ? AgentResult.failed(t.id(), "MODEL_ERROR", "429", new Usage(0, 0)) : done(t, "x"));
        Plan plan = new Plan(List.of(step("s1", "quant-analyst"), step("s2", "quant-analyst", "s1")));
        Clock clock = new MutableClock();

        RunResult r = director(new FakeCatalog(quant), plan, roomy(clock), new FakeStore(), 2, clock).run("q");

        assertThat(quant.tasks).hasSize(1);
        assertThat(r.steps()).extracting(Blackboard.StepState::status).containsExactly(StepStatus.FAILED, StepStatus.SKIPPED);
        assertThat(r.status()).isEqualTo(RunResult.Status.COMPLETE);
    }

    @Test
    void aSpecialistThatThrowsFailsItsStepAndTheRunSurvives() {
        FakeAgent bad = new FakeAgent("quant-analyst", t -> {
            throw new IllegalStateException("boom");
        });
        Clock clock = new MutableClock();

        RunResult r = director(new FakeCatalog(bad), new Plan(List.of(step("s1", "quant-analyst"))), roomy(clock), new FakeStore(), 2, clock).run("q");

        assertThat(r.steps().get(0).status()).isEqualTo(StepStatus.FAILED);
        assertThat(r.steps().get(0).detail()).contains("AGENT_ERROR").contains("boom");
    }

    @Test
    void theBoardIsSavedAfterEveryStep() {
        FakeAgent quant = new FakeAgent("quant-analyst", t -> done(t, "x"));
        FakeStore store = new FakeStore();
        Clock clock = new MutableClock();

        director(new FakeCatalog(quant), new Plan(List.of(step("s1", "quant-analyst"), step("s2", "quant-analyst"))), roomy(clock), store, 2, clock).run("q");

        assertThat(store.saved).hasSizeGreaterThanOrEqualTo(4); // start, after each of 2 steps, final
        assertThat(store.saved.get(store.saved.size() - 1).status()).isEqualTo(Blackboard.Status.COMPLETE);
    }

    @Test
    void aFailedPlanIsReportedAsFailedNotThrown() {
        Planner broken = new Planner(null, null, 1) {
            @Override
            public Plan plan(String question) {
                throw new PlanInvalid("no good plan");
            }
        };
        Clock clock = new MutableClock();
        FakeCatalog catalog = new FakeCatalog();

        RunResult r = new ResearchDirector(catalog, broken, new Router(catalog, 2), roomy(clock), new FakeStore(), clock,
                new Dispatcher(1, java.time.Duration.ofSeconds(5), clock), new ConflictDetector(), new NoCritique(),
                new MemoryRuns(), MemoryRuns.policy(), null, MemoryRuns.contexts()).run("q");

        assertThat(r.status()).isEqualTo(RunResult.Status.FAILED);
        assertThat(r.reason()).contains("PLAN_FAILED").contains("no good plan");
    }

    @Test
    void thePlanIsCheckedForUnknownAgentsDuplicateIdsAndForwardDependencies() {
        List<String> names = List.of("quant-analyst", "filing-analyst");
        assertThat(Planner.problems(new Plan(List.of(step("s1", "quant-analyst"), step("s2", "filing-analyst", "s1"))), names)).isEmpty();
        assertThat(Planner.problems(new Plan(List.of(step("s1", "writer"))), names)).anyMatch(p -> p.contains("unknown agent"));
        assertThat(Planner.problems(new Plan(List.of(step("s1", "quant-analyst"), step("s1", "quant-analyst"))), names)).anyMatch(p -> p.contains("twice"));
        assertThat(Planner.problems(new Plan(List.of(step("s1", "quant-analyst", "s2"), step("s2", "quant-analyst"))), names))
                .anyMatch(p -> p.contains("not an earlier step"));
    }

    @Test
    void onlyTheCoordinatorPackageCanWriteTheBlackboard() {
        List<String> writers = List.of("markRunning", "recordClaims", "handOff", "unresolved", "fail", "skip", "addUsage", "finish");
        for (Method m : Blackboard.class.getDeclaredMethods()) {
            if (writers.contains(m.getName())) {
                assertThat(Modifier.isPublic(m.getModifiers())).as(m.getName() + " must not be public").isFalse();
            }
        }
        assertThat(Arrays.stream(Blackboard.class.getDeclaredMethods()).map(Method::getName)).containsAll(writers);
    }
}
