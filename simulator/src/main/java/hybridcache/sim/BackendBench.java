package hybridcache.sim;

import hybridcache.core.ListKind;
import hybridcache.core.Query;

import java.util.List;
import java.util.Locale;

/** Times uncached backend searches per list kind, to see where simulator time goes. Not a result of the study. */
final class BackendBench {
    private BackendBench() {
    }

    static String run(int products, int searches, SimParams params) {
        Workload workload = new Workload(new WorkloadConfig(products, 5_000, 0.9, 0, ChangeMix.BALANCED, 1));
        Bm25Scoring scoring = new Bm25Scoring(workload.startingCatalogue());
        List<Query> queries = workload.queries();
        StringBuilder out = new StringBuilder("{\"products\":" + products + ",\"searches\":" + searches);
        for (ListKind kind : ListKind.values()) {
            for (int round = 0; round < 2; round++) { // round 0 warms the JIT
                SimBackend backend = new SimBackend(scoring, workload.startingCatalogue(), params.capacityD() + 1);
                long start = System.nanoTime();
                long sink = 0;
                for (int i = 0; i < searches; i++) {
                    sink += backend.search(queries.get(i % queries.size()), kind, params.capacityD() + 1).size();
                }
                double msPer = (System.nanoTime() - start) / 1e6 / searches;
                if (round == 1) {
                    out.append(String.format(Locale.ROOT, ",\"%sMsPerSearch\":%.3f,\"%sMeanResults\":%.1f",
                            kind, msPer, kind, (double) sink / searches));
                }
            }
        }
        return out.append("}").toString();
    }
}
