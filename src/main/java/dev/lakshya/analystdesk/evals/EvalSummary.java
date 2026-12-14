package dev.lakshya.analystdesk.evals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** The table per category. A run that broke is counted as an error, not as a wrong answer. */
public final class EvalSummary {

    private EvalSummary() {
    }

    public static String table(List<EvalResult> results) {
        Map<String, List<EvalResult>> groups = results.stream()
                .collect(Collectors.groupingBy(EvalResult::category, LinkedHashMap::new, Collectors.toList()));
        groups.put("ALL", results);
        StringBuilder sb = new StringBuilder("| Category | n | errors | accuracy | faithfulness | trajectory | avg tokens | avg ms |\n"
                + "|---|---|---|---|---|---|---|---|\n");
        groups.forEach((name, all) -> {
            List<EvalResult> ran = all.stream().filter(r -> r.error() == null).toList();
            var faith = ran.stream().filter(r -> r.faithfulness() != null).mapToDouble(EvalResult::faithfulness).average();
            sb.append("| ").append(name).append(" | ").append(all.size()).append(" | ").append(all.size() - ran.size())
                    .append(" | ").append(percent(ran, EvalResult::answerCorrect))
                    .append(" | ").append(faith.isPresent() ? Math.round(faith.getAsDouble() * 100) + "%" : "-")
                    .append(" | ").append(percent(ran, EvalResult::trajectoryOk))
                    .append(" | ").append(Math.round(ran.stream().mapToLong(EvalResult::tokens).average().orElse(0)))
                    .append(" | ").append(Math.round(ran.stream().mapToLong(EvalResult::latencyMillis).average().orElse(0)))
                    .append(" |\n");
        });
        return sb.toString();
    }

    private static String percent(List<EvalResult> results, java.util.function.Predicate<EvalResult> test) {
        return results.isEmpty() ? "-" : Math.round(100.0 * results.stream().filter(test).count() / results.size()) + "%";
    }
}
