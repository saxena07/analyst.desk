package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.FactChecker;
import dev.lakshya.analystdesk.agents.Writer;
import dev.lakshya.analystdesk.coordinator.CoordinatorTest.FakeAgent;
import dev.lakshya.analystdesk.coordinator.CoordinatorTest.FakeCatalog;
import dev.lakshya.analystdesk.hitl.HumanRequest;
import dev.lakshya.analystdesk.hitl.Run;
import dev.lakshya.analystdesk.hitl.RunState;
import dev.lakshya.analystdesk.tools.NoteStore;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static dev.lakshya.analystdesk.coordinator.CoordinatorTest.step;
import static dev.lakshya.analystdesk.coordinator.CritiqueLoopTest.done;
import static dev.lakshya.analystdesk.coordinator.CritiqueLoopTest.figure;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HumanInTheLoopTest {

    final MemoryRuns runs = new MemoryRuns();
    final Map<String, NoteStore.Note> notes = new HashMap<>();
    final CritiqueLoopTest.FakeModel model = new CritiqueLoopTest.FakeModel();
    final Plan plan = new Plan(List.of(step("s1", "quant-analyst"), step("s2", "quant-analyst", "s1")));

    /** A new Director over the same storage: what a restarted app looks like. */
    ResearchDirector app(FakeAgent quant) {
        Clock clock = Clock.systemUTC();
        FakeCatalog catalog = new FakeCatalog(quant);
        BudgetGuard budget = new BudgetGuard(50, 1_000_000, 1000, clock);
        Dispatcher dispatcher = new Dispatcher(3, Duration.ofSeconds(5), clock);
        CritiqueLoop critique = new CritiqueLoop(catalog, dispatcher, budget, new ConflictDetector(),
                new CritiqueLoopTest.FakeChecker(model), new CritiqueLoopTest.FakeBear(), new Writer(model, 1), clock, 1);
        NoteStore store = new NoteStore() {
            @Override
            public Optional<Note> find(String id) {
                return Optional.ofNullable(notes.get(id));
            }

            @Override
            public void put(Note note) {
                notes.put(note.noteId(), note);
            }
        };
        return new ResearchDirector(catalog, new CoordinatorTest.FakePlanner(plan), new Router(catalog, 2), budget,
                new CoordinatorTest.FakeStore(), clock, dispatcher, new ConflictDetector(), critique, runs,
                MemoryRuns.policy(), MemoryRuns.notebook(store), MemoryRuns.contexts());
    }

    FakeAgent quant(double value) {
        model.judgements = List.of(new FactChecker.Judgement("b1", Verdict.Outcome.ACCEPTED, "stated"));
        return new FakeAgent("quant-analyst", t -> done(t, figure(value)));
    }

    @Test
    void nothingRunsUntilThePlanIsApprovedEvenAcrossARestart() {
        FakeAgent quant = quant(1.24);
        Run waiting = app(quant).start("q", false);

        assertThat(waiting.state()).isEqualTo(RunState.AWAITING_PLAN_APPROVAL);
        assertThat(waiting.pending().type()).isEqualTo(HumanRequest.Type.APPROVE_PLAN);
        assertThat(waiting.pending().question()).contains("2000 specialist tokens");
        assertThat(quant.tasks).isEmpty();

        Run finished = app(quant).approve(waiting.runId());

        assertThat(finished.state()).isEqualTo(RunState.DONE);
        assertThat(finished.note().findings()).isNotEmpty();
        assertThat(quant.tasks).hasSize(2);
        assertThatThrownBy(() -> app(quant).approve(waiting.runId())).isInstanceOf(WrongState.class);
    }

    @Test
    void aRestartedRunDoesNotRedoFinishedSteps() {
        FakeAgent failsOnSecond = quant(1.24);
        ResearchDirector first = app(new FakeAgent("quant-analyst", t -> {
            if (t.id().equals("s2")) {
                throw new Error("the process died"); // an Error, so nothing records it: like a crash
            }
            return done(t, figure(1.24));
        }));
        Run waiting = first.start("q", false);
        try {
            first.approve(waiting.runId());
        } catch (Throwable expected) {
            // the crash
        }

        Run finished = app(failsOnSecond).advance(waiting.runId());

        assertThat(failsOnSecond.tasks).extracting(t -> t.id()).doesNotContain("s1");
        assertThat(finished.state()).isEqualTo(RunState.DONE);
    }

    @Test
    void anUnresolvableClaimEscalatesWithEvidenceAndAnAnswerResumesTheRun() {
        FakeAgent quant = quant(3.0); // the tool says 1.24, and the agent never learns

        Run waiting = app(quant).start("q", false);
        Run escalated = app(quant).approve(waiting.runId());

        assertThat(escalated.state()).isEqualTo(RunState.ESCALATED);
        assertThat(escalated.pending().type()).isEqualTo(HumanRequest.Type.RESOLVE_CLAIMS);
        assertThat(escalated.pending().evidence()).anyMatch(e -> e.contains("c1") && e.contains("the tool returned 1.24"));
        assertThat(escalated.note()).isNull();
        assertThatThrownBy(() -> app(quant).answer(waiting.runId(), List.of("c99"))).isInstanceOf(IllegalArgumentException.class);

        Run finished = app(quant).answer(waiting.runId(), List.of("c1"));

        assertThat(finished.state()).isEqualTo(RunState.DONE);
        assertThat(finished.note().findings()).hasSize(1);
    }

    @Test
    void theNoteIsWrittenOnlyAfterAnApproval() {
        FakeAgent quant = quant(1.24);
        Run waiting = app(quant).start("q", false);
        app(quant).approve(waiting.runId());

        Run asking = app(quant).requestSave(waiting.runId());

        assertThat(asking.state()).isEqualTo(RunState.AWAITING_ACTION_APPROVAL);
        assertThat(asking.pending().type()).isEqualTo(HumanRequest.Type.CONFIRM_ACTION);
        assertThat(notes).isEmpty();

        app(quant).approve(waiting.runId());

        assertThat(notes).containsOnlyKeys("run-" + waiting.runId());
    }

    @Test
    void rejectingThePlanCancelsAndRejectingTheSaveWritesNothing() {
        FakeAgent quant = quant(1.24);
        Run first = app(quant).start("q", false);
        assertThat(app(quant).reject(first.runId()).state()).isEqualTo(RunState.CANCELLED);
        assertThat(quant.tasks).isEmpty();

        Run second = app(quant).start("q", false);
        app(quant).approve(second.runId());
        app(quant).requestSave(second.runId());
        assertThat(app(quant).reject(second.runId()).state()).isEqualTo(RunState.DONE);
        assertThat(notes).isEmpty();
    }
}
