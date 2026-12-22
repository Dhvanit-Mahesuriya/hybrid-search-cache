package hybridcache.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reciprocal Rank Fusion over the first L entries of each list. */
public final class Rrf {
    private Rrf() {
    }

    /**
     * Returns the top K product IDs: RRF value descending, then product ID ascending.
     * Time O(L log L), space O(L).
     */
    public static List<Long> fuse(List<Long> text, List<Long> vector, int depthL, int topK, int rrfK) {
        Map<Long, RrfScore> sums = new HashMap<>();
        addRanks(sums, text, depthL, rrfK);
        addRanks(sums, vector, depthL, rrfK);

        List<Map.Entry<Long, RrfScore>> ranked = new ArrayList<>(sums.entrySet());
        ranked.sort(Map.Entry.<Long, RrfScore>comparingByValue().reversed()
                .thenComparing(Map.Entry.comparingByKey()));

        List<Long> top = new ArrayList<>(Math.min(topK, ranked.size()));
        for (int i = 0; i < Math.min(topK, ranked.size()); i++) {
            top.add(ranked.get(i).getKey());
        }
        return top;
    }

    private static void addRanks(Map<Long, RrfScore> sums, List<Long> ids, int depthL, int rrfK) {
        for (int i = 0; i < Math.min(depthL, ids.size()); i++) {
            int rank = i + 1;
            sums.compute(ids.get(i), (id, sum) -> (sum == null ? RrfScore.ZERO : sum).plusRank(rank, rrfK));
        }
    }
}
