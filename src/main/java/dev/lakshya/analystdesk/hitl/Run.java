package dev.lakshya.analystdesk.hitl;

import dev.lakshya.analystdesk.api.ResearchNote;
import dev.lakshya.analystdesk.coordinator.BoardState;
import dev.lakshya.analystdesk.coordinator.Plan;
import dev.lakshya.analystdesk.coordinator.RunResult;

import java.util.List;

/**
 * Everything needed to carry a run on, in another request or another process. LESSON: nothing about a waiting run
 * lives in memory; if it is not in here, a restart loses it.
 *
 * autonomous runs skip every pause (tests and evals). reviewed: the critic has run. answered: a person has
 * already dealt with the escalation, so it is not raised again.
 */
public record Run(String runId, String question, RunState state, boolean autonomous, Plan plan, BoardState board,
                  List<RunResult.TraceEntry> trace, HumanRequest pending, boolean reviewed, boolean answered,
                  String reason, ResearchNote note) {

    public Run with(RunState newState, HumanRequest request) {
        return new Run(runId, question, newState, autonomous, plan, board, trace, request, reviewed, answered, reason, note);
    }

    public Run progress(BoardState newBoard, List<RunResult.TraceEntry> newTrace, boolean isReviewed, String why) {
        return new Run(runId, question, state, autonomous, plan, newBoard, newTrace, pending, isReviewed, answered, why, note);
    }

    public Run markAnswered() {
        return new Run(runId, question, state, autonomous, plan, board, trace, pending, reviewed, true, reason, note);
    }

    public Run withNote(ResearchNote written) {
        return new Run(runId, question, state, autonomous, plan, board, trace, pending, reviewed, answered, reason, written);
    }
}
