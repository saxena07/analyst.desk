package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.api.ResearchNote;

import java.util.List;

/** For tests about planning and dispatch: skips the critic stage. */
class NoCritique extends CritiqueLoop {

    NoCritique() {
        super(null, null, null, null, null, null, null, null, 1);
    }

    @Override
    public void review(Blackboard board, List<RunResult.TraceEntry> trace) {
    }

    @Override
    public ResearchNote write(Blackboard board, List<RunResult.TraceEntry> trace) {
        return null;
    }
}
