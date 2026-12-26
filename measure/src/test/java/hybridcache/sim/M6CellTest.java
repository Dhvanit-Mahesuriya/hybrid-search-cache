package hybridcache.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.search.LuceneCatalog;
import hybridcache.search.TextAnalysis;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;

/** The settings of the 40 runs are those of D19, section 1. */
class M6CellTest {
    @Test
    void theRunsAreThoseOfD19() {
        M6Cell.Config c = M6Cell.Config.of(0.9, 1, "BALANCED", 501);
        assertEquals(100_000, c.products());
        assertEquals(20_000, c.warmup());
        assertEquals(200_000, c.measured());
        assertEquals(10_000, c.epochChanges());
        assertEquals(2_000, c.checkAllFirst());
        assertEquals(100, M6Cell.CHECK_EVERY);
        assertEquals(7_920_000, M6Cell.mainBudgetBytes());
        List<M6Cell.Config> plan = M6Cell.plan();
        assertEquals(40, plan.size());
        assertEquals(40, new HashSet<>(plan.stream().map(M6Cell.Config::runName).toList()).size());
        Set<Long> seeds = new HashSet<>();
        Set<String> cells = new HashSet<>();
        for (M6Cell.Config p : plan) {
            seeds.add(p.seed());
            cells.add(p.alpha() + " " + p.rate() + " " + p.mix());
            assertEquals(c.products(), p.products());
            assertEquals(c.measured(), p.measured());
        }
        assertEquals(Set.of(501L, 502L, 503L, 504L, 505L), seeds);
        assertEquals(Set.of("0.9 1 BALANCED", "0.9 1 PRICE_HEAVY", "0.9 10 BALANCED", "0.9 10 PRICE_HEAVY", "1.2 1 BALANCED",
                "1.2 1 PRICE_HEAVY", "1.2 10 BALANCED", "1.2 10 PRICE_HEAVY"), cells);
    }

    @Test
    void theLineUpIsThatOfD19() {
        TextAnalysis analysis = new TextAnalysis();
        try (LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis, 10_000)) {
            catalog.startEpoch();
            LuceneExact exact = new LuceneExact(catalog, analysis, 111, 100);
            List<Simulation.Entrant> lineUp = M6Cell.lineUp(catalog.scoring(), exact);
            assertEquals(DecisionM6.expectedStrategies(), lineUp.stream().map(e -> e.strategy().name()).toList());
            for (Simulation.Entrant e : lineUp.subList(1, lineUp.size())) {
                assertEquals(7_920_000, e.budgetBytes(), e.strategy().name());
            }
            assertTrue(lineUp.subList(1, 17).stream().allMatch(Simulation.Entrant::budgetIndependent));
        }
    }
}
