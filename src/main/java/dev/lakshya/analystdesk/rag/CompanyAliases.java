package dev.lakshya.analystdesk.rag;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds the bank and fiscal year a question talks about. A stand-in for a real company master table. */
final class CompanyAliases {

    private static final Map<String, List<String>> ALIASES = new LinkedHashMap<>();
    private static final Pattern YEAR = Pattern.compile("\\b(?:FY|fiscal(?: year)?)\\s?(?:20)?(\\d{2})\\b", Pattern.CASE_INSENSITIVE);

    static {
        ALIASES.put("HDFCBANK", List.of("hdfcbank", "hdfc bank", "hdfc"));
        ALIASES.put("ICICIBANK", List.of("icicibank", "icici bank", "icici"));
        ALIASES.put("SBIN", List.of("sbin", "sbi", "state bank of india"));
    }

    private CompanyAliases() {
    }

    /** The single company named in the text, or null if none or several are named (a comparison). */
    static String company(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        String found = null;
        for (var e : ALIASES.entrySet()) {
            boolean mentioned = e.getValue().stream().anyMatch(a -> Pattern.compile("\\b" + Pattern.quote(a) + "\\b").matcher(lower).find());
            if (mentioned) {
                if (found != null) {
                    return null;
                }
                found = e.getKey();
            }
        }
        return found;
    }

    /** The single fiscal year named in the text, as FYxx, or null. */
    static String fiscalYear(String text) {
        Matcher m = YEAR.matcher(text);
        String found = null;
        while (m.find()) {
            String fy = "FY" + m.group(1);
            if (found != null && !found.equals(fy)) {
                return null;
            }
            found = fy;
        }
        return found;
    }
}
