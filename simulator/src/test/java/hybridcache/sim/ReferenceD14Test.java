package hybridcache.sim;

import hybridcache.core.Product;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks the D14 part of RefSimulation on its own. It was written from the text of D14 and D15 before the simulator
 * had any code for D14, so this test shows that the written rules never return a stale result, and that every rule
 * is used at least once. The comparison with the simulator is in ReferenceComparisonTest.
 */
class ReferenceD14Test {
    @ParameterizedTest
    @EnumSource(ChangeMix.class)
    void theWrittenRulesNeverReturnAStaleResult(ChangeMix mix) {
        int topK = 10;
        int depthL = 20;
        int spareR = 1;
        Workload workload = new Workload(new WorkloadConfig(300, 60, 0.9, 120, mix, 21));
        List<Product> start = List.copyOf(workload.startingCatalogue());
        List<Event> events = new ArrayList<>();
        for (Iterator<Event> it = workload.events(2_500); it.hasNext(); ) {
            events.add(it.next());
        }
        List<RefSimulation.RefVariant> variants = new ArrayList<>();
        // With 384 dimensions a full entry takes at most 2,464 bytes here and a small one 1,764. All 60 queries fit
        // as small entries from 105,840 bytes on; only then do full entries live long enough to need a refill.
        for (long budget : new long[]{10_400, 26_000, 65_000, 117_000}) {
            variants.add(new RefSimulation.RefVariant(budget, 384, 16));
        }
        variants.add(new RefSimulation.RefVariant(26_000, 384, 8));
        variants.add(new RefSimulation.RefVariant(26_000, 64, 16));
        List<RefSimulation.RefCounts14> rows = RefSimulation.runD14(start, events, new Bm25Scoring(start),
                topK, depthL, spareR, 60, variants, 200);

        assertEquals(4 * variants.size(), rows.size());
        long evicted = 0;
        long invalidated = 0;
        long refill = 0;
        long bothKinds = 0;
        for (RefSimulation.RefCounts14 r : rows) {
            System.out.println("ReferenceD14Test " + mix + " " + r);
            assertEquals(0, r.staleReads(), r + " is stale");
            assertEquals(r.listSearches(), r.first() + r.evicted() + r.invalidated() + r.refill(), r + " causes");
            assertTrue(r.endBytes() <= r.variant().budgetBytes(), r + " exceeds its budget");
            if (r.strategy().equals("shrink")) {
                evicted += r.evicted();
                invalidated += r.invalidated();
                refill += r.refill();
                bothKinds += r.endFull() > 0 && r.endSmall() > 0 ? 1 : 0;
            }
        }
        assertTrue(evicted > 0 && invalidated > 0 && refill > 0 && bothKinds > 0, "a rule of shrink was never used: "
                + "evicted " + evicted + ", invalidated " + invalidated + ", refill " + refill
                + ", rows with full and small entries " + bothKinds);
    }
}
