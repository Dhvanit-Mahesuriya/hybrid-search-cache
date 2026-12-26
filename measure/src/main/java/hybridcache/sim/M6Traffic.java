package hybridcache.sim;

import hybridcache.core.Query;
import hybridcache.search.EsciTraffic;
import hybridcache.search.TextAnalysis;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Random;

/**
 * The events of one M6 run (D19): reads of the real queries with Zipf popularity, and changes that arrive as in D9
 * (before each request, a change with probability rate / 1,000). The same as {@link Workload#events}, with real
 * queries and real products. A change is applied to the helper and the index before it is handed out.
 */
final class M6Traffic implements Iterator<Event> {
    private final EsciTraffic traffic;
    private final LuceneExact exact;
    private final TextAnalysis analysis;
    private final List<Query> queries;
    private final int[] popularityRankToQuery;
    private final Zipf popularity;
    private final Random trafficRnd;
    private final int changesPer1000;
    private final long requests;
    private long served = 0;
    private long changes = 0;
    private Event pending = null;

    /** The seed streams are those of the simulator: 3 for the traffic, 6 for the order of popularity (Workload). */
    M6Traffic(EsciTraffic traffic, LuceneExact exact, TextAnalysis analysis, double zipfAlpha, int changesPer1000, long seed,
              long requests) {
        this(traffic, exact, analysis, zipfAlpha, changesPer1000, seed, Workload.subSeed(seed, 3), requests);
    }

    /**
     * With its own seed for the draws of the traffic, and the popularity order of {@code seed}. For parallel readers of
     * D19 section 4: the same popular queries, but not the same sequence in lockstep.
     */
    M6Traffic(EsciTraffic traffic, LuceneExact exact, TextAnalysis analysis, double zipfAlpha, int changesPer1000, long seed,
              long trafficSeed, long requests) {
        this.traffic = traffic;
        this.exact = exact;
        this.analysis = analysis;
        this.queries = traffic.queries();
        this.popularityRankToQuery = new int[queries.size()];
        for (int i = 0; i < popularityRankToQuery.length; i++) {
            popularityRankToQuery[i] = i;
        }
        Random queryRnd = new Random(Workload.subSeed(seed, 6));
        for (int i = popularityRankToQuery.length - 1; i > 0; i--) { // as Workload.shuffle
            int j = queryRnd.nextInt(i + 1);
            int tmp = popularityRankToQuery[i];
            popularityRankToQuery[i] = popularityRankToQuery[j];
            popularityRankToQuery[j] = tmp;
        }
        this.popularity = new Zipf(queries.size(), zipfAlpha);
        this.trafficRnd = new Random(trafficSeed);
        this.changesPer1000 = changesPer1000;
        this.requests = requests;
    }

    /** The seed of the changes (stream 2, as the simulator's changes). */
    static long changeSeed(long seed) {
        return Workload.subSeed(seed, 2);
    }

    @Override
    public boolean hasNext() {
        return pending != null || served < requests;
    }

    @Override
    public Event next() {
        if (!hasNext()) {
            throw new NoSuchElementException();
        }
        if (pending != null) {
            Event e = pending;
            pending = null;
            return e;
        }
        served++;
        Event read = new Event.Read(queries.get(popularityRankToQuery[popularity.sample(trafficRnd)]));
        if (trafficRnd.nextInt(1000) < changesPer1000) {
            pending = read;
            EsciTraffic.Write w = traffic.nextChange();
            changes++;
            return new Event.Write(exact.apply(w), w.before() == null ? null : w.before().analyzed(analysis));
        }
        return read;
    }

    long changes() {
        return changes;
    }

    /** The query with this popularity rank (0 = the most popular) in this run's order. */
    Query queryAtRank(int rank) {
        return queries.get(popularityRankToQuery[rank]);
    }
}
