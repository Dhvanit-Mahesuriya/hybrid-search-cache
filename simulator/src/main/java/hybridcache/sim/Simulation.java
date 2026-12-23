package hybridcache.sim;

import hybridcache.core.Query;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Runs every strategy in lockstep on one event stream, so all of them see identical traffic and changes.
 *
 * <p>For each request, the fresh result is computed first. That fills the backend's memo, so the strategies'
 * own searches for this request are answered from it and the timed calls measure only cache-side work.
 * Every strategy still pays for its searches in the list-search count.
 */
final class Simulation {
    private static final class Tracker {
        final Strategy strategy;
        final long budgetBytes;
        final boolean budgetIndependent;
        long[] causesAtStart = new long[SearchCause.values().length];
        final LatencyHistogram readTimes = new LatencyHistogram();
        final LatencyHistogram changeTimes = new LatencyHistogram();
        long reads;
        long stale;
        long hits;
        long changes;
        long searchesAtStart;

        Tracker(Strategy strategy, long budgetBytes, boolean budgetIndependent) {
            this.strategy = strategy;
            this.budgetBytes = budgetBytes;
            this.budgetIndependent = budgetIndependent;
        }
    }

    private Simulation() {
    }

    /** {@code budgetIndependent}: one instance stands for every budget (it can never fill the smallest). */
    record Entrant(Strategy strategy, long budgetBytes, boolean budgetIndependent) {
        Entrant(Strategy strategy, long budgetBytes) {
            this(strategy, budgetBytes, false);
        }
    }

    /** Every this many reads, the kept lists of the query are checked against a full search. */
    static final int CHECK_EVERY = 100;

    static List<StrategyResult> run(SimBackend backend, SimParams params, List<Entrant> entrants,
                                    Iterator<Event> events, long warmupReads) {
        List<Tracker> trackers = new ArrayList<>();
        for (Entrant e : entrants) {
            trackers.add(new Tracker(e.strategy(), e.budgetBytes(), e.budgetIndependent()));
        }
        long readIndex = 0;
        boolean measuring = warmupReads == 0;
        while (events.hasNext()) {
            Event event = events.next();
            switch (event) {
                case Event.Write w -> {
                    backend.apply(w.change());
                    for (Tracker t : trackers) {
                        long start = System.nanoTime();
                        t.strategy.change(w.change(), w.before());
                        long elapsed = System.nanoTime() - start;
                        if (measuring) {
                            t.changes++;
                            t.changeTimes.record(elapsed);
                        }
                    }
                }
                case Event.Read r -> {
                    if (!measuring && readIndex == warmupReads) {
                        measuring = true;
                        for (Tracker t : trackers) {
                            t.searchesAtStart = t.strategy.listSearches();
                            t.causesAtStart = t.strategy.searchesByCause();
                        }
                    }
                    Query q = r.query();
                    if ((readIndex + 1) % CHECK_EVERY == 0) {
                        backend.checkAgainstFullSearch(q);
                    }
                    List<Long> fresh = backend.freshTopK(q, params.depthL(), params.topK(), params.rrfK());
                    for (Tracker t : trackers) {
                        long before = t.strategy.listSearches();
                        long start = System.nanoTime();
                        List<Long> answer = t.strategy.read(q, readIndex);
                        long elapsed = System.nanoTime() - start;
                        if (measuring) {
                            t.reads++;
                            t.readTimes.record(elapsed);
                            if (!answer.equals(fresh)) {
                                t.stale++;
                            }
                            if (t.strategy.listSearches() == before) {
                                t.hits++;
                            }
                        }
                    }
                    readIndex++;
                }
            }
        }
        List<StrategyResult> results = new ArrayList<>();
        for (Tracker t : trackers) {
            long[] causes = t.strategy.searchesByCause();
            for (int i = 0; i < causes.length; i++) {
                causes[i] -= t.causesAtStart[i];
            }
            results.add(new StrategyResult(t.strategy.name(), t.budgetBytes, t.budgetIndependent, causes, t.reads, t.stale, t.hits,
                    t.strategy.listSearches() - t.searchesAtStart, t.changes,
                    t.readTimes.sumNanos(), t.readTimes.percentile(0.50), t.readTimes.percentile(0.95),
                    t.readTimes.percentile(0.99),
                    t.changeTimes.sumNanos(), t.changeTimes.percentile(0.50), t.changeTimes.percentile(0.95),
                    t.changeTimes.percentile(0.99),
                    t.strategy.entries(), t.strategy.accountedBytes()));
        }
        return results;
    }
}
