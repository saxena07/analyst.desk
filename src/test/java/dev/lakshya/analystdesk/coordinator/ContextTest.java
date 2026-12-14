package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.AgentResult.Claim;
import dev.lakshya.analystdesk.agents.AgentResult.Confidence;
import dev.lakshya.analystdesk.agents.AgentResult.Fact;
import dev.lakshya.analystdesk.memory.Compactor;
import dev.lakshya.analystdesk.memory.ContextBuilder;
import dev.lakshya.analystdesk.memory.NoteMemory;
import dev.lakshya.analystdesk.memory.Procedures;
import dev.lakshya.analystdesk.memory.TokenCounter;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static dev.lakshya.analystdesk.coordinator.CoordinatorTest.step;
import static org.assertj.core.api.Assertions.assertThat;

class ContextTest {

    static ContextBuilder builder(int budget, NoteMemory memory) {
        return new ContextBuilder(new TokenCounter(), new Compactor(), new Procedures(), memory, budget);
    }

    /** s1 has twenty long claims; s2 depends on it. */
    static Blackboard crowded() {
        Blackboard board = Blackboard.start("r", "q", new Plan(List.of(step("s1", "a"), step("s2", "a", "s1"))), 0);
        List<Claim> claims = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            claims.add(new Claim("A long statement about lending number " + i + " ".repeat(1) + "x".repeat(200), List.of("chunk-" + i),
                    Confidence.HIGH, i == 0 ? new Fact("HDFCBANK", "GNPA_PCT", "FY24", 1.24, "PERCENT") : null));
        }
        board.recordClaims("s1", "a", claims);
        return board;
    }

    @Test
    void compactionKeepsEveryClaimIdAndCitation() {
        Blackboard board = crowded();

        ContextBuilder.Context context = builder(500, (q, k) -> List.of()).build(board.step("s2").orElseThrow().step(), board);

        String earlier = context.inputs().get("results of earlier steps");
        assertThat(context.compacted()).isTrue();
        assertThat(context.tokens()).isLessThan(context.fullTokens() / 2);
        assertThat(earlier).contains("GNPA_PCT FY24 = 1.24");
        board.claims().forEach(c -> assertThat(earlier).contains(c.id() + ":").contains(c.claim().citations().get(0)));
    }

    @Test
    void withRoomNothingIsCompacted() {
        Blackboard board = crowded();

        ContextBuilder.Context context = builder(100_000, (q, k) -> List.of()).build(board.step("s2").orElseThrow().step(), board);

        assertThat(context.compacted()).isFalse();
        assertThat(context.tokens()).isEqualTo(context.fullTokens());
    }

    @Test
    void aProcedureIsLoadedOnlyWhenTheTaskMatches() {
        Blackboard board = crowded();
        ContextBuilder builder = builder(100_000, (q, k) -> List.of());

        assertThat(builder.build(new PlanStep("x", "a", "Explain HDFC asset quality", List.of()), board).inputs()).containsKey("procedure");
        assertThat(builder.build(new PlanStep("x", "a", "List HDFC branch openings", List.of()), board).inputs()).doesNotContainKey("procedure");
    }

    @Test
    void aRecalledNoteIsIncludedMarkedAsNotCitableOrDroppedIfTooBig() {
        NoteMemory memory = (q, k) -> List.of(new NoteMemory.Recalled("run-1", "t", "HDFC looked stable.", 0.9));
        Blackboard board = crowded();
        PlanStep task = new PlanStep("x", "a", "How did HDFC look?", List.of());

        ContextBuilder.Context roomy = builder(1000, memory).build(task, board);
        ContextBuilder.Context tight = builder(8, memory).build(task, board);

        assertThat(roomy.inputs().toString()).contains("NOT a citable source").contains("run-1");
        assertThat(roomy.notes()).extracting(NoteMemory.Recalled::noteId).containsExactly("run-1");
        assertThat(tight.inputs()).isEmpty();
        assertThat(tight.dropped()).containsExactly("note run-1");
    }
}
