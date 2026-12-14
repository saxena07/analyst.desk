package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.AgentResult;
import dev.lakshya.analystdesk.agents.AgentResult.Claim;
import dev.lakshya.analystdesk.agents.AgentResult.Confidence;
import dev.lakshya.analystdesk.agents.AgentResult.Fact;
import dev.lakshya.analystdesk.agents.AgentResult.Usage;
import dev.lakshya.analystdesk.agents.Task;
import dev.lakshya.analystdesk.coordinator.CoordinatorTest.FakeAgent;
import dev.lakshya.analystdesk.coordinator.CoordinatorTest.FakeCatalog;
import dev.lakshya.analystdesk.coordinator.CoordinatorTest.FakeStore;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.lakshya.analystdesk.coordinator.CoordinatorTest.done;
import static dev.lakshya.analystdesk.coordinator.CoordinatorTest.step;
import static org.assertj.core.api.Assertions.assertThat;

class ParallelDispatchTest {

    static RunResult run(FakeCatalog catalog, Plan plan, int concurrency, Duration timeout) {
        Clock clock = Clock.systemUTC();
        return new ResearchDirector(catalog, new CoordinatorTest.FakePlanner(plan), new Router(catalog, 2),
                new BudgetGuard(50, 1_000_000, 1000, clock), new FakeStore(), clock,
                new Dispatcher(concurrency, timeout, clock), new ConflictDetector(), new NoCritique(),
                new MemoryRuns(), MemoryRuns.policy(), null, MemoryRuns.contexts()).run("q");
    }

    static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static Plan three() {
        return new Plan(List.of(step("s1", "a"), step("s2", "a"), step("s3", "a")));
    }

    @Test
    void readyStepsRunAtTheSameTime() {
        CyclicBarrier allThree = new CyclicBarrier(3); // only opens if all three are running at once
        FakeAgent a = new FakeAgent("a", t -> {
            try {
                allThree.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException | BrokenBarrierException | TimeoutException e) {
                throw new IllegalStateException("not parallel");
            }
            return done(t, "x");
        });

        RunResult r = run(new FakeCatalog(a), three(), 3, Duration.ofSeconds(5));

        assertThat(r.trace()).extracting(RunResult.TraceEntry::outcome).containsExactly("DONE", "DONE", "DONE");
    }

    @Test
    void aSlowStepTimesOutAndTheOthersStillSucceed() {
        FakeAgent a = new FakeAgent("a", t -> {
            if (t.id().equals("s2")) {
                sleep(10_000);
            }
            return done(t, "x");
        });

        RunResult r = run(new FakeCatalog(a), three(), 3, Duration.ofMillis(300));

        assertThat(r.trace()).extracting(RunResult.TraceEntry::outcome).containsExactly("DONE", "TIMED_OUT", "DONE");
        assertThat(r.claims()).hasSize(2);
        assertThat(r.millis()).isLessThan(5_000);
    }

    @Test
    void theConcurrencyLimitIsRespected() {
        AtomicInteger running = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        FakeAgent a = new FakeAgent("a", t -> {
            most.accumulateAndGet(running.incrementAndGet(), Math::max);
            sleep(100);
            running.decrementAndGet();
            return done(t, "x");
        });

        run(new FakeCatalog(a), three(), 2, Duration.ofSeconds(5));

        assertThat(most.get()).isEqualTo(2);
    }

    static AgentResult gnpa(Task t, double value) {
        Claim c = new Claim("GNPA was " + value, List.of("cite"), Confidence.HIGH,
                new Fact("HDFCBANK", "GNPA_PCT", "FY24", value, "PERCENT"));
        return AgentResult.done(t.id(), List.of(c), List.of(), new Usage(1, 1));
    }

    @Test
    void twoAgentsGivingDifferentValuesAreRecordedAsAConflict() {
        FakeAgent a = new FakeAgent("a", t -> gnpa(t, 1.24));
        FakeAgent b = new FakeAgent("b", t -> gnpa(t, 3.0));

        RunResult r = run(new FakeCatalog(a, b), new Plan(List.of(step("s1", "a"), step("s2", "b"))), 3, Duration.ofSeconds(5));

        assertThat(r.conflicts()).hasSize(1);
        assertThat(r.conflicts().get(0).sides()).extracting(ConflictDetector.Side::value).containsExactly(1.24, 3.0);
        assertThat(r.claims()).hasSize(2); // detected and recorded, not resolved
    }

    @Test
    void theSameValueTwiceIsNotAConflict() {
        FakeAgent a = new FakeAgent("a", t -> gnpa(t, 1.24));

        RunResult r = run(new FakeCatalog(a), new Plan(List.of(step("s1", "a"), step("s2", "a"))), 3, Duration.ofSeconds(5));

        assertThat(r.conflicts()).isEmpty();
    }
}
