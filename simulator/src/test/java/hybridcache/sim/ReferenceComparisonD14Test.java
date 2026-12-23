package hybridcache.sim;

import hybridcache.core.Product;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Compares every count of the four D14 strategies with RefSimulation, which was written from the text of D14 and D15
 * before the simulator had these strategies. The reference looks up old product versions itself, so this also checks
 * the versions that the events carry.
 */
class ReferenceComparisonD14Test {
    /**
     * With L = 20, a small entry of 384 dimensions takes at most 1,764 bytes, and 60 of them 105,840. The budgets go
     * from a few small entries up to all of them plus some full ones, so every rule of D14 is used.
     */
    static final List<RefSimulation.RefVariant> VARIANTS = List.of(
            new RefSimulation.RefVariant(10_400, 384, 16),
            new RefSimulation.RefVariant(65_000, 384, 16),
            new RefSimulation.RefVariant(108_000, 384, 16),
            new RefSimulation.RefVariant(117_000, 384, 16),
            new RefSimulation.RefVariant(112_000, 384, 8),
            new RefSimulation.RefVariant(26_000, 64, 16),
            new RefSimulation.RefVariant(36_000, 64, 16));

    static Stream<Arguments> cases() {
        List<Arguments> out = new ArrayList<>();
        for (ChangeMix mix : ChangeMix.values()) {
            for (int spareR : new int[]{0, 1, 10}) {
                out.add(Arguments.of(mix, spareR));
            }
        }
        return out.stream();
    }

    @ParameterizedTest
    @MethodSource("cases")
    void everyCountMatchesTheReference(ChangeMix mix, int spareR) {
        SimParams params = new SimParams(10, 20, spareR, 60);
        Workload workload = new Workload(new WorkloadConfig(300, 60, 0.9, 120, mix, 41 + spareR));
        List<Product> start = List.copyOf(workload.startingCatalogue());
        List<Event> events = new ArrayList<>();
        for (Iterator<Event> it = workload.events(2_500); it.hasNext(); ) {
            events.add(it.next());
        }
        Bm25Scoring scoring = new Bm25Scoring(start);
        long warmup = 200;

        SimBackend backend = new SimBackend(scoring, start, params.capacityD() + 1);
        List<D14.Row> rows = new ArrayList<>();
        for (RefSimulation.RefVariant v : VARIANTS) {
            rows.addAll(D14.withVectors(params, scoring, backend, v.budgetBytes(), v.vectorDims(), v.bytesPerListEntry()));
        }
        List<StrategyResult> ours = Simulation.run(backend, params, rows.stream().map(D14.Row::entrant).toList(),
                events.iterator(), warmup);
        List<RefSimulation.RefCounts14> ref = RefSimulation.runD14(start, events, scoring, params.topK(),
                params.depthL(), params.spareR(), params.rrfK(), VARIANTS, warmup);

        assertEquals(4 * VARIANTS.size(), ref.size());
        assertEquals(ref.size(), ours.size());
        long evicted = 0;
        long invalidated = 0;
        long refill = 0;
        long full = 0;
        for (int i = 0; i < ref.size(); i++) {
            RefSimulation.RefCounts14 expected = ref.get(i);
            StrategyResult got = ours.get(i);
            int small = rows.get(i).entrant().strategy().smallEntries();
            RefSimulation.RefCounts14 counts = new RefSimulation.RefCounts14(got.strategy(),
                    new RefSimulation.RefVariant(got.budgetBytes(), rows.get(i).vectorDims(), rows.get(i).listEntryBytes()),
                    got.reads(), got.staleReads(), got.hits(), got.listSearches(), got.searches(SearchCause.FIRST),
                    got.searches(SearchCause.EVICTED), got.searches(SearchCause.INVALIDATED),
                    got.searches(SearchCause.REFILL), got.changes(), got.endEntries() - small, small, got.endBytes());
            assertEquals(expected, counts, mix + " R=" + spareR);
            assertEquals(0, got.staleReads(), counts + " is stale");
            if (got.strategy().equals("shrink")) {
                evicted += counts.evicted();
                invalidated += counts.invalidated();
                refill += counts.refill();
                full += counts.endFull();
            }
        }
        System.out.println("ReferenceComparisonD14Test " + mix + " R=" + spareR + " shrink: evicted " + evicted
                + ", invalidated " + invalidated + ", refill " + refill + ", full entries at the end " + full);
        assertTrue(evicted > 0 && invalidated > 0 && full > 0, "a rule of shrink was not used");
        assertTrue(spareR > 1 || refill > 0, "few spare entries must cause refills");
    }
}
