package dev.lakshya.analystdesk.memory;

import java.util.List;

/** Long-term memory across runs, searched by meaning. */
public interface NoteMemory {

    record Recalled(String noteId, String title, String text, double similarity) {
    }

    List<Recalled> recall(String question, int limit);
}
