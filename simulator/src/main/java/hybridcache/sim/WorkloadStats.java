package hybridcache.sim;

import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.core.ScoredId;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Workload facts D9 asks for before any strategy comparison, on the starting catalogue:
 * the tie rate per list kind and the top-100 overlap between the text and vector lists.
 */
final class WorkloadStats {
    private WorkloadStats() {
    }

    static String report(WorkloadConfig config, SimParams params) {
        Workload workload = new Workload(config);
        Bm25Scoring scoring = new Bm25Scoring(workload.startingCatalogue());
        SimBackend backend = new SimBackend(scoring, workload.startingCatalogue(), params.capacityD());
        int depth = params.capacityD();
        long[] tiePairs = new long[2];
        long[] pairs = new long[2];
        long[] shortLists = new long[2]; // lists with fewer than D matches (exhausted at build)
        long textUnderL = 0;
        double[] overlap = new double[workload.queries().size()];
        int qi = 0;
        for (Query q : workload.queries()) {
            List<ScoredId> text = backend.search(q, ListKind.TEXT, depth + 1);
            List<ScoredId> vector = backend.search(q, ListKind.VECTOR, depth + 1);
            int k = 0;
            for (List<ScoredId> list : List.of(text, vector)) {
                int n = Math.min(depth, list.size());
                for (int i = 1; i < n; i++) {
                    pairs[k]++;
                    if (Double.compare(list.get(i).score(), list.get(i - 1).score()) == 0) {
                        tiePairs[k]++;
                    }
                }
                if (list.size() <= depth) {
                    shortLists[k]++;
                }
                k++;
            }
            if (text.size() < params.depthL()) {
                textUnderL++;
            }
            Set<Long> textTop = new HashSet<>(SimBackend.ids(text.subList(0, Math.min(100, text.size()))));
            long common = vector.subList(0, Math.min(100, vector.size())).stream()
                    .filter(s -> textTop.contains(s.productId())).count();
            overlap[qi++] = common / 100.0;
        }
        Arrays.sort(overlap);
        int n = overlap.length;
        return String.format(Locale.ROOT,
                "{\"simulated\":true,\"products\":%d,\"queries\":%d,\"seed\":%d,\"depthD\":%d,"
                        + "\"textTieRate\":%.6f,\"vectorTieRate\":%.6f,\"textAdjacentPairs\":%d,\"vectorAdjacentPairs\":%d,"
                        + "\"textListsExhaustedAtBuild\":%.4f,\"vectorListsExhaustedAtBuild\":%.4f,"
                        + "\"textListsUnderL\":%.4f,"
                        + "\"top100OverlapMean\":%.4f,\"top100OverlapMedian\":%.4f,\"top100OverlapP10\":%.4f,\"top100OverlapP90\":%.4f}",
                config.products(), n, config.seed(), depth,
                ratio(tiePairs[0], pairs[0]), ratio(tiePairs[1], pairs[1]), pairs[0], pairs[1],
                ratio(shortLists[0], n), ratio(shortLists[1], n), ratio(textUnderL, n),
                Arrays.stream(overlap).average().orElse(0), quantile(overlap, 0.5), quantile(overlap, 0.1),
                quantile(overlap, 0.9));
    }

    private static double ratio(long a, long b) {
        return b == 0 ? 0 : (double) a / b;
    }

    /** Nearest-rank quantile of sorted values. */
    static double quantile(double[] sorted, double q) {
        int rank = (int) Math.ceil(q * sorted.length);
        return sorted[Math.max(0, Math.min(sorted.length - 1, rank - 1))];
    }

    static List<String> reportAll(int[] sizes, long seed, SimParams params) {
        List<String> out = new ArrayList<>();
        for (int size : sizes) {
            out.add(report(new WorkloadConfig(size, 5_000, 0.9, 0, ChangeMix.BALANCED, seed), params));
        }
        return out;
    }
}
