package dev.lakshya.analystdesk.rag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reciprocal rank fusion: a chunk's score is the sum of 1/(60 + rank) over every list it appears in. */
final class RankFusion {

    private static final int K = 60;

    private RankFusion() {
    }

    // LESSON: scores from different searches (cosine similarity vs keyword rank) cannot be added together;
    // they are on different scales. Ranks can. A chunk near the top of BOTH lists wins.
    static List<CitedChunk> fuse(List<List<CitedChunk>> rankedLists, int k) {
        Map<String, Double> score = new LinkedHashMap<>();
        Map<String, CitedChunk> byId = new LinkedHashMap<>();
        for (List<CitedChunk> list : rankedLists) {
            for (int rank = 0; rank < list.size(); rank++) {
                CitedChunk c = list.get(rank);
                score.merge(c.chunkId(), 1.0 / (K + rank + 1), Double::sum);
                byId.putIfAbsent(c.chunkId(), c);
            }
        }
        List<CitedChunk> fused = new ArrayList<>();
        score.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue(Comparator.reverseOrder()))
                .limit(k).forEach(e -> {
                    CitedChunk c = byId.get(e.getKey());
                    fused.add(new CitedChunk(c.chunkId(), c.source(), c.page(), c.text(), e.getValue()));
                });
        return fused;
    }
}
