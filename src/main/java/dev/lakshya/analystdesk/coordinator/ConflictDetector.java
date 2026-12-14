package dev.lakshya.analystdesk.coordinator;

import dev.lakshya.analystdesk.agents.AgentResult.Fact;
import dev.lakshya.analystdesk.coordinator.Blackboard.ClaimEntry;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Finds claims that give different values for the same bank, metric, period and unit. It does not pick a winner. */
@Component
public class ConflictDetector {

    public record Side(String claimId, String stepId, String agent, double value, List<String> citations) {
    }

    public record Conflict(String company, String metric, String period, String unit, List<Side> sides) {
    }

    private record Key(String company, String metric, String period, String unit) {
    }

    // LESSON: conflicts are found by code comparing typed fields, not by asking a model whether two sentences agree.
    public List<Conflict> find(List<ClaimEntry> claims) {
        Map<Key, List<Side>> byKey = new LinkedHashMap<>();
        for (ClaimEntry c : claims) {
            Fact f = c.claim().fact();
            if (f == null || f.company() == null || f.metric() == null || f.period() == null || f.value() == null) {
                continue;
            }
            Key key = new Key(norm(f.company()), norm(f.metric()), norm(f.period()), norm(f.unit()));
            byKey.computeIfAbsent(key, k -> new ArrayList<>())
                    .add(new Side(c.id(), c.stepId(), c.agent(), f.value(), c.claim().citations()));
        }
        List<Conflict> out = new ArrayList<>();
        byKey.forEach((k, sides) -> {
            double min = sides.stream().mapToDouble(Side::value).min().orElse(0);
            double max = sides.stream().mapToDouble(Side::value).max().orElse(0);
            if (max - min > 0.005) {
                out.add(new Conflict(k.company(), k.metric(), k.period(), k.unit(), List.copyOf(sides)));
            }
        });
        return out;
    }

    private static String norm(String s) {
        return s == null ? "" : s.strip().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_");
    }
}
