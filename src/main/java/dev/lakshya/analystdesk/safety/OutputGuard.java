package dev.lakshya.analystdesk.safety;

import dev.lakshya.analystdesk.api.ResearchNote;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Last check on a finished note: no advice, and nothing without a citation. */
@Component
public class OutputGuard {

    // Phrases, not words: reports legitimately say "sales of NPAs" and "securities held".
    private static final Pattern ADVICE = Pattern.compile(
            "\\b(you|investors|we)\\s+(should|recommend|suggest|advise)\\b|\\bI\\s+recommend\\b"
                    + "|\\b(buy|sell|hold)\\s+(rating|recommendation)\\b|\\b(buy|sell)\\s+(the|this)\\s+(stock|share)"
                    + "|\\btarget\\s+price\\b|\\b(strong buy|attractive (buy|investment))\\b|(^|[.!]\\s+)(BUY|SELL|HOLD)\\b",
            Pattern.CASE_INSENSITIVE);

    /** Empty means the note may be shown. */
    public List<String> violations(ResearchNote note) {
        List<String> out = new ArrayList<>();
        check(out, "summary", note.summary());
        List<ResearchNote.Finding> all = new ArrayList<>(note.findings());
        all.addAll(note.bearCase());
        for (ResearchNote.Finding f : all) {
            check(out, "finding", f.claim());
            if (f.evidence() == null || f.evidence().isBlank()) {
                out.add("uncited claim: " + f.claim());
            }
        }
        return out;
    }

    private static void check(List<String> out, String where, String text) {
        if (ADVICE.matcher(text).find()) {
            out.add("advice language in " + where + ": " + text);
        }
    }
}
