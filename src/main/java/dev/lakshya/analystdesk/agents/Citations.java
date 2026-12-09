package dev.lakshya.analystdesk.agents;

import java.util.List;

/**
 * Decides whether a citation is real. A citation is evidence only if a tool this run actually called produced it.
 * LESSON: "every claim carries a citation" is enforced here, in code, not just asked for in the prompt.
 *  - a chunk id, for example HDFCBANK-FY24-annual-report-p328-c1, is valid if it appears in a tool result;
 *  - a tool reference, for example getFinancials(HDFCBANK, GNPA_PCT, FY24), is valid if that tool was called.
 */
final class Citations {

    private Citations() {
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
