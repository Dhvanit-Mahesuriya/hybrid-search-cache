package hybridcache.sim;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * No cache, clear-all, delete-affected and repair must never return a stale result.
 * A small budget forces LRU eviction; a high change rate forces invalidation, repair and refills.
 * The TTL caches act as a check that the stale counter can see staleness at all.
 */
class NeverStaleTest {
    static final Set<String> MUST_BE_FRESH = Set.of("no-cache", "clear-all", "delete-affected", "repair");

    @ParameterizedTest
    @EnumSource(ChangeMix.class)
    void exactStrategiesAreNeverStale(ChangeMix mix) {
        SimParams params = SimParams.DEFAULT;
        WorkloadConfig config = new WorkloadConfig(2_000, 400, 0.9, 50, mix, 11);
        Workload workload = new Workload(config);
        Bm25Scoring scoring = new Bm25Scoring(workload.startingCatalogue());
        SimBackend backend = new SimBackend(scoring, workload.startingCatalogue(), params.capacityD() + 1);
        long smallBudget = Strategies.budgetBytes(params, 40); // far fewer than the 400 queries
        List<Simulation.Entrant> lineUp = Strategies.lineUp(params, scoring, backend, new long[]{smallBudget});

        List<StrategyResult> results = Simulation.run(backend, params, lineUp, workload.events(6_000), 1_000);

        long ttlStale = 0;
        for (StrategyResult r : results) {
            System.out.println("NeverStaleTest mix=" + mix + " " + r.toJson());
            assertEquals(5_000, r.reads());
            if (MUST_BE_FRESH.contains(r.strategy())) {
                assertEquals(0, r.staleReads(), r.strategy() + " returned a stale result");
            } else {
                ttlStale += r.staleReads();
            }
            if (r.budgetBytes() > 0) {
                assertTrue(r.endBytes() <= r.budgetBytes(), r.strategy() + " exceeds its budget");
            }
        }
        for (StrategyResult r : results) {
            long sum = 0;
            for (SearchCause c : SearchCause.values()) {
                sum += r.searches(c);
            }
            assertEquals(r.listSearches(), sum, r.strategy() + ": searches by cause must add up");
            assertEquals(r.strategy().startsWith("ttl") || r.strategy().equals("clear-all"), r.budgetIndependent());
        }
        assertTrue(backend.checkSearches() > 0, "the periodic full-search check must run");
        StrategyResult repair = find(results, "repair");
        StrategyResult deleteAffected = find(results, "delete-affected");
        assertTrue(repair.endEntries() < 400 && repair.endEntries() > 0, "the budget must force eviction");
        assertTrue(repair.changes() > 100, "the run must contain many changes");
        assertTrue(deleteAffected.endEntries() > 0);
        assertTrue(ttlStale > 0, "long TTLs must be seen as stale under changes");
    }

    /**
     * The four strategies of D14 with K = 10, L = 100, R = 10, at three budgets. 400 small entries of 384 dimensions
     * take about 704,000 bytes, so the largest budget leaves room for full entries and the smallest evicts small ones.
     * With 2,000 products, many queries have fewer than L matches in a list.
     */
    @ParameterizedTest
    @EnumSource(ChangeMix.class)
    void theStrategiesOfD14AreNeverStale(ChangeMix mix) {
        SimParams params = D14.PARAMS;
        Workload workload = new Workload(new WorkloadConfig(2_000, 400, 0.9, 50, mix, 12));
        Bm25Scoring scoring = new Bm25Scoring(workload.startingCatalogue());
        SimBackend backend = new SimBackend(scoring, workload.startingCatalogue(), params.capacityD() + 1);
        List<D14.Row> rows = new ArrayList<>();
        for (long budget : new long[]{900_000, 500_000, 100_000}) {
            rows.addAll(D14.withVectors(params, scoring, backend, budget, D14.VECTOR_DIMS, D14.LIST_ENTRY_BYTES));
        }
        List<StrategyResult> results = Simulation.run(backend, params, rows.stream().map(D14.Row::entrant).toList(),
                workload.events(6_000), 1_000);

        for (int i = 0; i < results.size(); i++) {
            StrategyResult r = results.get(i);
            int small = rows.get(i).entrant().strategy().smallEntries();
            System.out.println("NeverStaleTest D14 mix=" + mix + " small=" + small + " " + r.toJson());
            assertEquals(5_000, r.reads());
            assertEquals(0, r.staleReads(), r.strategy() + " returned a stale result");
            assertTrue(r.endBytes() <= r.budgetBytes(), r.strategy() + " exceeds its budget");
        }
        Strategy large = rows.get(1).entrant().strategy();
        assertEquals("shrink", large.name());
        assertTrue(large.smallEntries() > 0 && large.entries() > large.smallEntries(), "both kinds of entries must be used");
        assertTrue(results.get(9).searches(SearchCause.EVICTED) > 0, "the small budget must evict");
    }

    static StrategyResult find(List<StrategyResult> results, String name) {
        return results.stream().filter(r -> r.strategy().equals(name)).findFirst().orElseThrow();
    }
}
