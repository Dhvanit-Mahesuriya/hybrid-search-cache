package hybridcache.sim;

import hybridcache.core.Query;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * The loop of {@link Simulation}, for M6 (D19): every strategy in lockstep on one stream of events, each read compared
 * with the fresh answer. Two differences, both from D19:
 * <ul>
 *   <li>The check of the helper comes after the fresh answer, so the lists that were used are the ones checked. It runs
 *       at every read of the first {@code checkAllFirst} measured reads, and at every {@code checkEvery}-th read.</li>
 *   <li>For each strategy, the reads, searches and searches caused by a change are also counted for short queries
 *       (D19, section 2).</li>
 * </ul>
 * Changes are applied to the backend by the event stream before it hands them out, as Simulation does before the
 * strategies see them. M6SimulationTest checks that the counts equal those of Simulation on the same events.
 */
final class M6Simulation {
    /** One strategy's result: the fields of the simulator, and the counts for short queries. */
    record Result(StrategyResult base, long shortReads, long shortSearches, long shortInvalidated, int smallEntries) {
    }

    private static final class Tracker {
        final Simulation.Entrant entrant;
        long[] causesAtStart = new long[SearchCause.values().length];
        final LatencyHistogram readTimes = new LatencyHistogram();
        final LatencyHistogram changeTimes = new LatencyHistogram();
        long reads;
        long stale;
        long hits;
        long changes;
        long searchesAtStart;
        long shortReads;
        long shortSearches;
        long shortInvalidated;

        Tracker(Simulation.Entrant entrant) {
            this.entrant = entrant;
        }

        Strategy strategy() {
            return entrant.strategy();
        }
    }

    private M6Simulation() {
    }

    static List<Result> run(Fresh fresh, SimParams params, List<Simulation.Entrant> entrants, Iterator<Event> events, long warmupReads,
                            long checkAllFirst, long checkEvery) {
        List<Tracker> trackers = new ArrayList<>();
        for (Simulation.Entrant e : entrants) {
            trackers.add(new Tracker(e));
        }
        int invalidated = SearchCause.INVALIDATED.ordinal();
        long readIndex = 0;
        boolean measuring = warmupReads == 0;
        while (events.hasNext()) {
            Event event = events.next();
            switch (event) {
                case Event.Write w -> {
                    for (Tracker t : trackers) {
                        long start = System.nanoTime();
                        t.strategy().change(w.change(), w.before());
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
                            t.searchesAtStart = t.strategy().listSearches();
                            t.causesAtStart = t.strategy().searchesByCause();
                        }
                    }
                    Query q = r.query();
                    List<Long> answerNow = fresh.freshTopK(q, params.depthL(), params.topK(), params.rrfK());
                    if ((measuring && readIndex - warmupReads < checkAllFirst) || (readIndex + 1) % checkEvery == 0) {
                        fresh.checkAgainstFullSearch(q);
                    }
                    boolean isShort = fresh.isShort(q);
                    for (Tracker t : trackers) {
                        long before = t.strategy().listSearches();
                        long invalidatedBefore = measuring && isShort ? t.strategy().searchesByCause()[invalidated] : 0;
                        long start = System.nanoTime();
                        List<Long> answer = t.strategy().read(q, readIndex);
                        long elapsed = System.nanoTime() - start;
                        if (measuring) {
                            long searched = t.strategy().listSearches() - before;
                            t.reads++;
                            t.readTimes.record(elapsed);
                            if (!answer.equals(answerNow)) {
                                t.stale++;
                            }
                            if (searched == 0) {
                                t.hits++;
                            }
                            if (isShort) {
                                t.shortReads++;
                                t.shortSearches += searched;
                                t.shortInvalidated += t.strategy().searchesByCause()[invalidated] - invalidatedBefore;
                            }
                        }
                    }
                    readIndex++;
                }
            }
        }
        List<Result> results = new ArrayList<>();
        for (Tracker t : trackers) {
            long[] causes = t.strategy().searchesByCause();
            for (int i = 0; i < causes.length; i++) {
                causes[i] -= t.causesAtStart[i];
            }
            StrategyResult base = new StrategyResult(t.strategy().name(), t.entrant.budgetBytes(), t.entrant.budgetIndependent(), causes,
                    t.reads, t.stale, t.hits, t.strategy().listSearches() - t.searchesAtStart, t.changes,
                    t.readTimes.sumNanos(), t.readTimes.percentile(0.50), t.readTimes.percentile(0.95), t.readTimes.percentile(0.99),
                    t.changeTimes.sumNanos(), t.changeTimes.percentile(0.50), t.changeTimes.percentile(0.95),
                    t.changeTimes.percentile(0.99), t.strategy().entries(), t.strategy().accountedBytes());
            results.add(new Result(base, t.shortReads, t.shortSearches, t.shortInvalidated, t.strategy().smallEntries()));
        }
        return results;
    }
}
