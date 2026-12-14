package dev.lakshya.analystdesk.memory;

import dev.lakshya.analystdesk.coordinator.Blackboard.ClaimEntry;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Shortens earlier claims. LESSON: decide what MUST survive (claim id, figure, citations) and what may be lost
 * (the wording). No model is used: a summary by a model could drop a citation, and nothing would notice.
 */
@Component
public class Compactor {

    private static final int KEEP_CHARS = 60;

    public String compact(List<ClaimEntry> claims) {
        StringBuilder sb = new StringBuilder();
        for (ClaimEntry c : claims) {
            String text = c.claim().text();
            sb.append("- ").append(c.id()).append(": ");
            var f = c.claim().fact();
            if (f != null && f.value() != null) {
                sb.append(f.company()).append(' ').append(f.metric()).append(' ').append(f.period()).append(" = ")
                        .append(f.value()).append(' ').append(f.unit() == null ? "" : f.unit());
            } else {
                sb.append(text.length() <= KEEP_CHARS ? text : text.substring(0, KEEP_CHARS) + "...");
            }
            sb.append(" [").append(String.join(", ", c.claim().citations())).append("]\n");
        }
        return sb.toString();
    }
}
