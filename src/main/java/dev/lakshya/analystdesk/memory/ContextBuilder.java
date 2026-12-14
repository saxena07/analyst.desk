package dev.lakshya.analystdesk.memory;

import dev.lakshya.analystdesk.coordinator.Blackboard;
import dev.lakshya.analystdesk.coordinator.PlanStep;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Decides what one specialist is given. LESSON: the context window is a budget. Things go in by priority: the
 * instruction and what earlier steps established are never dropped (they are compacted); the rest only if it fits.
 */
@Component
public class ContextBuilder {

    /** inputs go into the Task. tokens is what was built; fullTokens what "send everything" would have been. */
    public record Context(Map<String, String> inputs, int tokens, int fullTokens, boolean compacted,
                          List<String> dropped, List<NoteMemory.Recalled> notes) {
    }

    private final TokenCounter counter;
    private final Compactor compactor;
    private final Procedures procedures;
    private final NoteMemory memory;
    private final int budget;

    public ContextBuilder(TokenCounter counter, Compactor compactor, Procedures procedures, NoteMemory memory,
                          @Value("${analyst.context.budget-tokens}") int budget) {
        this.counter = counter;
        this.compactor = compactor;
        this.procedures = procedures;
        this.memory = memory;
        this.budget = budget;
    }

    public Context build(PlanStep step, Blackboard board) {
        Map<String, String> inputs = new LinkedHashMap<>();
        List<String> dropped = new ArrayList<>();
        int used = counter.count(step.instruction());
        int full = used;

        String earlier = board.contextFor(step);
        boolean compacted = false;
        if (!earlier.isBlank()) {
            full += counter.count(earlier);
            if (used + counter.count(earlier) > budget) {
                earlier = compactor.compact(board.claimsFor(step));
                compacted = true;
            }
            used += counter.count(earlier);
            inputs.put("results of earlier steps", earlier);
        }

        String procedure = String.join("\n\n", procedures.matching(step.instruction()));
        if (!procedure.isBlank()) {
            full += counter.count(procedure);
            if (used + counter.count(procedure) <= budget) {
                used += counter.count(procedure);
                inputs.put("procedure", procedure);
            } else {
                dropped.add("procedure");
            }
        }

        List<NoteMemory.Recalled> used_notes = new ArrayList<>();
        StringBuilder notes = new StringBuilder();
        for (NoteMemory.Recalled note : memory.recall(step.instruction(), 3)) {
            String text = "From saved note " + note.noteId() + ": " + note.text() + "\n";
            full += counter.count(text);
            if (used + counter.count(text) <= budget) {
                used += counter.count(text);
                notes.append(text);
                used_notes.add(note);
            } else {
                dropped.add("note " + note.noteId());
            }
        }
        if (!notes.isEmpty()) {
            inputs.put("earlier research notes (background only, NOT a citable source: check with your tools)", notes.toString());
        }
        return new Context(inputs, used, full, compacted, dropped, used_notes);
    }
}
