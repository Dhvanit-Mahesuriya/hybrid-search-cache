package hybridcache.sim;

import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.core.Scoring;
import hybridcache.search.EsciData;
import hybridcache.search.EsciTraffic;
import hybridcache.search.LuceneCatalog;
import hybridcache.search.ShopProduct;
import hybridcache.search.TextAnalysis;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.apache.lucene.store.Directory;

/** One savings run of M6 (D19, section 1): one cell and one seed, every strategy on the real index. */
final class M6Cell {
    static final int PRODUCTS = 100_000;
    static final int WARMUP = 20_000;
    static final int MEASURED = 200_000;
    static final int EPOCH_CHANGES = 10_000; // D16
    static final int CHECK_ALL_FIRST = 2_000; // D19, change 1 of the student
    static final int CHECK_EVERY = 100;
    static final long[] SEEDS = {501, 502, 503, 504, 505};
    static final long TIMING_SEED = 500; // development and timing only, never a result
    static final int MAIN_BUDGET_ENTRIES = 1_500;
    static final double[] ALPHAS = {0.9, 1.2};
    static final int[] RATES = {1, 10};
    static final String[] MIXES = {"BALANCED", "PRICE_HEAVY"};

    /**
     * One cell and seed. {@code products}, {@code warmup}, {@code measured}, {@code epochChanges} and
     * {@code checkAllFirst} differ from the constants of D19 only in tests.
     */
    record Config(int products, double alpha, int rate, String mix, long seed, int warmup, int measured, int epochChanges,
                  int checkAllFirst) {
        static Config of(double alpha, int rate, String mix, long seed) {
            return new Config(PRODUCTS, alpha, rate, mix, seed, WARMUP, MEASURED, EPOCH_CHANGES, CHECK_ALL_FIRST);
        }

        String runName() {
            return String.format(Locale.ROOT, "p%d-a%s-r%d-%s-s%d", products, alpha, rate, mix, seed);
        }
    }

    record Output(List<String> results, String cellJson) {
    }

    private M6Cell() {
    }

    /** The 40 result runs (8 cells × 5 seeds), in a fixed order. */
    static List<Config> plan() {
        List<Config> plan = new ArrayList<>();
        for (long seed : SEEDS) {
            for (double alpha : ALPHAS) {
                for (int rate : RATES) {
                    for (String mix : MIXES) {
                        plan.add(Config.of(alpha, rate, mix, seed));
                    }
                }
            }
        }
        return plan;
    }

    static long mainBudgetBytes() {
        return D14.budgetBytes(MAIN_BUDGET_ENTRIES);
    }

    /** No cache, the 16 TTL values, delete-affected and small entries only, with the main budget of D14. */
    static List<Simulation.Entrant> lineUp(Scoring scoring, LuceneExact exact) {
        SimParams params = D14.PARAMS;
        long budget = mainBudgetBytes();
        EntrySize size = MemoryModel.counting(D14.VECTOR_DIMS, D14.LIST_ENTRY_BYTES);
        List<Simulation.Entrant> out = new ArrayList<>();
        out.add(new Simulation.Entrant(new NoCache(params, exact), 0));
        for (long ttl : Strategies.TTL_SWEEP) {
            // As in D14: stopOnEviction, and marked independent of the budget. A TTL entry holds only the top K, so all
            // 5,000 queries fit; an eviction would stop the run.
            out.add(new Simulation.Entrant(new TtlCache(params, ttl, exact, budget, true), budget, true));
        }
        out.add(new Simulation.Entrant(new DeleteAffectedCache(params, scoring, exact, budget, size), budget));
        out.add(new Simulation.Entrant(new SmallOnlyCache(params, scoring, exact, budget, size), budget));
        return out;
    }

    static Output run(EsciData data, Config c, Directory index) throws IOException {
        long started = System.nanoTime();
        TextAnalysis analysis = new TextAnalysis();
        EsciTraffic traffic = EsciTraffic.open(data, c.products(), c.mix(), M6Traffic.changeSeed(c.seed()));
        try (LuceneCatalog catalog = new LuceneCatalog(index, analysis, c.epochChanges())) {
            long seq = 0;
            for (ShopProduct p : traffic.startingProducts()) {
                catalog.upsert(++seq, p);
            }
            catalog.startEpoch();
            long epochAtStart = catalog.epoch();
            double indexSeconds = (System.nanoTime() - started) / 1e9;
            SimParams params = D14.PARAMS;
            LuceneExact exact = new LuceneExact(catalog, analysis, params.capacityD() + 1, params.depthL());
            // D19, section 2: short queries at the start. This fills the helper's lists of every query; the strategies
            // count their own searches, so their numbers do not change.
            int shortAtStart = 0;
            int filtered = 0;
            int shortFilteredText = 0;
            for (Query q : traffic.queries()) {
                if (exact.isShort(q)) {
                    shortAtStart++;
                }
                if (!q.filter().equals(Filter.ANY)) {
                    filtered++;
                    if (exact.search(q, ListKind.TEXT, params.depthL()).size() < params.depthL()) {
                        shortFilteredText++;
                    }
                }
            }
            List<Simulation.Entrant> lineUp = lineUp(catalog.scoring(), exact);
            M6Traffic events = new M6Traffic(traffic, exact, analysis, c.alpha(), c.rate(), c.seed(), (long) c.warmup() + c.measured());
            List<M6Simulation.Result> results = M6Simulation.run(exact, params, lineUp, events, c.warmup(), c.checkAllFirst(), CHECK_EVERY);
            String cell = String.format(Locale.ROOT,
                    "\"real\":\"ESCI products and queries; simulated prices, popularity, traffic and changes\",\"products\":%d,"
                            + "\"queries\":%d,\"alpha\":%s,\"rate\":%d,\"mix\":\"%s\",\"seed\":%d,\"warmup\":%d,\"measured\":%d,"
                            + "\"epochChanges\":%d,\"epochAtStart\":%d,\"epochAtEnd\":%d,\"changesInRun\":%d,\"computedSearches\":%d,"
                            + "\"checkSearches\":%d,\"checkedReads\":%d,\"shortQueriesAtStart\":%d,\"filteredQueries\":%d,"
                            + "\"shortFilteredTextAtStart\":%d,",
                    c.products(), traffic.queries().size(), c.alpha(), c.rate(), c.mix(), c.seed(), c.warmup(), c.measured(),
                    c.epochChanges(), epochAtStart, catalog.epoch(), events.changes(), exact.computedSearches(), exact.checkSearches(),
                    exact.checkedReads(), shortAtStart, filtered, shortFilteredText);
            List<String> lines = new ArrayList<>();
            for (M6Simulation.Result r : results) {
                lines.add("{" + cell + String.format(Locale.ROOT, "\"shortReads\":%d,\"shortSearches\":%d,\"shortInvalidated\":%d,"
                        + "\"endSmallEntries\":%d,", r.shortReads(), r.shortSearches(), r.shortInvalidated(), r.smallEntries())
                        + r.base().toJson().substring(1));
            }
            String cellJson = String.format(Locale.ROOT, "\"indexSeconds\":%.1f,\"runSeconds\":%.1f", indexSeconds,
                    (System.nanoTime() - started) / 1e9);
            return new Output(lines, cellJson);
        }
    }
}
