package dev.lakshya.analystdesk.agents;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Decides whether a citation is real. A citation is evidence only if a tool this run actually called produced it.
 * LESSON: "every claim carries a citation" is enforced here, in code, not just asked for in the prompt.
 *  - a chunk id, for example HDFCBANK-FY24-annual-report-p328-c1, is valid if it appears in a tool result;
 *  - a tool reference, for example getFinancials(HDFCBANK, GNPA_PCT, FY24), is valid if that tool was called.
 */
final class Citations {

    private Citations() {
    }

    /** For a tool reference, what that tool returned in this run. Chunk ids are looked up in the store instead. */
    static Optional<String> toolOutput(String citation, List<LoopTrace.Entry> trace) {
        int paren = citation == null ? -1 : citation.indexOf('(');
        if (paren <= 0) {
            return Optional.empty();
        }
        String tool = citation.substring(0, paren).replace("[", "").strip();
        String out = trace.stream()
                .filter(e -> e.kind() == LoopTrace.Kind.TOOL_CALL && e.detail().startsWith(tool + "(") && e.detail().contains(" -> "))
                .map(e -> e.detail().substring(e.detail().indexOf(" -> ") + 4).replace("\\\"", "\""))
                .collect(Collectors.joining("\n"));
        return out.isEmpty() ? Optional.empty() : Optional.of(out);
    }

    static boolean valid(String citation, List<LoopTrace.Entry> trace) {
        if (citation == null) {
            return false;
        }
        String c = citation.strip();
        if (c.startsWith("[") && c.endsWith("]")) {
            c = c.substring(1, c.length() - 1).strip();
        }
        if (c.isEmpty()) {
            return false;
        }
        int paren = c.indexOf('(');
        if (paren > 0) {
            String tool = c.substring(0, paren).strip();
            return trace.stream().anyMatch(e -> e.kind() == LoopTrace.Kind.TOOL_CALL && e.detail().startsWith(tool + "("));
        }
        // Look only at what the tool returned (the text after " -> "), and only at a real chunkId field, so a
        // citation cannot "match" a word from the model's own arguments.
        String field = "\"chunkId\":\"" + c + "\"";
        // Over MCP the tool's JSON arrives wrapped inside another JSON string, so its quotes are escaped (\"):
        // un-escape before looking for the field.
        return trace.stream().anyMatch(e -> e.kind() == LoopTrace.Kind.TOOL_CALL && e.detail().contains(" -> ")
                && e.detail().substring(e.detail().indexOf(" -> ")).replace("\\\"", "\"").contains(field));
    }
}
