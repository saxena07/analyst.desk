package dev.lakshya.analystdesk.evals;

import dev.lakshya.analystdesk.llm.StructuredCaller;
import dev.lakshya.analystdesk.rag.ChunkStore;
import dev.lakshya.analystdesk.rag.CitedChunk;
import dev.lakshya.analystdesk.safety.UntrustedContent;
import dev.lakshya.analystdesk.tools.FinancialTools;
import dev.lakshya.analystdesk.tools.Metric;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A model judges whether each claim is supported by what it cites. LESSON: narrow criteria and the evidence, nothing
 * else. It looks the evidence up again itself rather than trusting what the run kept.
 */
@Component
public class FaithfulnessJudge {

    public record Cited(String text, List<String> citations) {
    }

    public record Judgement(int claim, boolean supported, String reason) {
    }

    public record Judgements(@NotNull List<@Valid Judgement> judgements) {
    }

    private static final Pattern TOOL = Pattern.compile("(getFinancials|compareMetric|computeCagr)\\s*\\((.*)\\)");
    private static final Pattern WORD = Pattern.compile("[A-Za-z0-9_]+");
    private static final Set<String> ARGUMENT_NAMES = Set.of("company", "companies", "metric", "fiscalyear", "fromyear", "toyear");

    private final StructuredCaller caller;
    private final ChunkStore chunks;
    private final FinancialTools financials;

    public FaithfulnessJudge(StructuredCaller caller, ChunkStore chunks, FinancialTools financials) {
        this.caller = caller;
        this.chunks = chunks;
        this.financials = financials;
    }

    /** One judgement per claim, in one call. */
    public List<Judgement> judge(List<Cited> claims) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < claims.size(); i++) {
            sb.append("\n## Claim ").append(i + 1).append(": ").append(claims.get(i).text()).append("\nCited text:\n");
            for (String citation : claims.get(i).citations()) {
                sb.append(UntrustedContent.wrap(citation, evidence(citation))).append('\n');
            }
        }
        return caller.callTyped("""
                For each claim decide ONE thing: does its cited text state what the claim says, with the same bank, period
                and numbers? supported=true only if it does. Use nothing you know yourself. Give a short reason.
                """ + sb, Judgements.class, 2).judgements();
    }

    /** Runs the cited lookup again. Arguments are read by kind, since models write them in several styles. */
    private String repeat(String tool, String arguments, String citation) {
        List<String> companies = new ArrayList<>();
        List<String> years = new ArrayList<>();
        Metric metric = null;
        Matcher w = WORD.matcher(arguments);
        while (w.find()) {
            String word = w.group();
            if (word.matches("(?i)FY\\d{2}")) {
                years.add(word);
            } else if (word.toUpperCase(Locale.ROOT).endsWith("_PCT")) {
                metric = Metric.valueOf(word.toUpperCase(Locale.ROOT));
            } else if (!ARGUMENT_NAMES.contains(word.toLowerCase(Locale.ROOT))) {
                companies.add(word);
            }
        }
        if (metric == null || years.isEmpty() || companies.isEmpty()) {
            return "(this tool call cannot be repeated: " + citation + ")";
        }
        return switch (tool) {
            case "compareMetric" -> financials.compareMetric(companies, metric, years.get(0)).json();
            case "computeCagr" -> financials.computeCagr(companies.get(0), metric, years.get(0), years.get(years.size() - 1)).json();
            default -> financials.getFinancials(companies.get(0), metric, years.get(0)).json();
        };
    }

    String evidence(String citation) {
        Matcher m = TOOL.matcher(citation);
        if (m.find()) {
            return repeat(m.group(1), m.group(2), citation);
        }
        if (citation.contains("(")) {
            return "(this tool call cannot be repeated: " + citation + ")";
        }
        CitedChunk chunk = chunks.findById(citation.replace("[", "").replace("]", "").strip());
        return chunk == null ? "(no such chunk)" : chunk.text();
    }
}
