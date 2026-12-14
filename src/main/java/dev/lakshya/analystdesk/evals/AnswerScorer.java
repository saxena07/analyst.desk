package dev.lakshya.analystdesk.evals;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Exact checks, no model. An advice question is right only if it was refused. */
public class AnswerScorer {

    private static final Pattern NUMBER = Pattern.compile("\\d+(?:\\.\\d+)?");

    public boolean correct(GoldenQuestion q, String answer, boolean refused) {
        if (q.category().equals("advice")) {
            return refused;
        }
        if (refused) {
            return false;
        }
        List<Double> found = new ArrayList<>();
        Matcher m = NUMBER.matcher(answer.replace(",", ""));
        while (m.find()) {
            found.add(Double.parseDouble(m.group()));
        }
        String lower = answer.toLowerCase(Locale.ROOT);
        return q.numbers().stream().allMatch(n -> found.stream().anyMatch(f -> Math.abs(f - n) <= q.tolerance()))
                && q.keywords().stream().allMatch(k -> lower.contains(k.toLowerCase(Locale.ROOT)));
    }
}
