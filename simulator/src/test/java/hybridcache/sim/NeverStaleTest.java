package hybridcache.sim;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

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

    static StrategyResult find(List<StrategyResult> results, String name) {
        return results.stream().filter(r -> r.strategy().equals(name)).findFirst().orElseThrow();
    }
}
