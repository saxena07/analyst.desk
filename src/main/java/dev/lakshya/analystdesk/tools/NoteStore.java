package dev.lakshya.analystdesk.tools;

import java.util.Optional;

/** Where saved notes live: memory.Notebook in the application. */
public interface NoteStore {

    record Note(String noteId, String title, String text) {
    }

    Optional<Note> find(String noteId);

    void put(Note note);
}
