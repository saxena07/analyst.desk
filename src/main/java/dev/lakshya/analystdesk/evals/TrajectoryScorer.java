package dev.lakshya.analystdesk.evals;

import dev.lakshya.analystdesk.coordinator.RunResult.TraceEntry;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** The path, not the answer: were the right specialists used, within the expected work, without going in circles? */
public class TrajectoryScorer {

    public boolean ok(GoldenQuestion q, List<TraceEntry> trace) {
        List<TraceEntry> steps = trace.stream().filter(t -> !t.stepId().equals("-")).toList();
        Set<String> used = steps.stream().map(TraceEntry::agent).collect(Collectors.toSet());
        boolean repeated = steps.stream().map(t -> t.agent() + "|" + t.instruction()).distinct().count() < steps.size();
        return used.containsAll(q.agents()) && steps.size() <= q.maxSteps() && !repeated;
    }
}
