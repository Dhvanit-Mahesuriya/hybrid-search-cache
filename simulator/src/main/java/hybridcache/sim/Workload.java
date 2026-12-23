package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.Filter;
import hybridcache.core.Product;
import hybridcache.core.Query;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Generates the starting catalogue, the query set and the request and change stream of one run (D9).
 * Separate random streams per purpose, all derived from the seed, so the stream is fully reproducible.
 */
final class Workload {
    static final int CATEGORIES = 20;
    static final double CATEGORY_FILTER_SHARE = 0.5;
    static final double PRICE_FILTER_SHARE = 0.3;
    static final double QUERY_SAME_CLUSTER = 0.8;
    static final double[] QUERY_LENGTH_PROBABILITY = {0.20, 0.35, 0.30, 0.15}; // 1, 2, 3, 4 terms
    static final long MAX_ID = 1L << 40;

    private final WorkloadConfig config;
    private final TextAndVectorModel model;
    private final Random changeRnd;
    private final Random trafficRnd;
    private final Random idRnd;
    private final Set<Long> usedIds = new HashSet<>();
    private final List<Long> liveIds = new ArrayList<>();
    private final Map<Long, Integer> liveIndex = new HashMap<>();
    private final Map<Long, Product> live = new HashMap<>();
    private final Map<Long, Integer> clusterOf = new HashMap<>();
    private final List<Product> startingCatalogue;
    private final List<Query> queries = new ArrayList<>();
    private final int[] popularityRankToQuery;
    private final Zipf popularity;
    private long seq = 0;

    Workload(WorkloadConfig config) {
        this.config = config;
        this.model = new TextAndVectorModel(new Random(subSeed(config.seed(), 1)));
        this.changeRnd = new Random(subSeed(config.seed(), 2));
        this.trafficRnd = new Random(subSeed(config.seed(), 3));
        this.idRnd = new Random(subSeed(config.seed(), 4));
        Random catalogueRnd = new Random(subSeed(config.seed(), 5));
        Random queryRnd = new Random(subSeed(config.seed(), 6));

        List<Product> start = new ArrayList<>();
        for (int i = 0; i < config.products(); i++) {
            Product p = newProduct(catalogueRnd);
            start.add(p);
            addLive(p);
        }
        startingCatalogue = Collections.unmodifiableList(start);

        long[] sortedPrices = start.stream().mapToLong(Product::priceCents).sorted().toArray();
        for (int i = 0; i < config.queries(); i++) {
            queries.add(newQuery(queryRnd, i, sortedPrices));
        }
        popularityRankToQuery = new int[config.queries()];
        Arrays.setAll(popularityRankToQuery, i -> i);
        shuffle(popularityRankToQuery, queryRnd);
        popularity = new Zipf(config.queries(), config.zipfAlpha());
    }

    List<Product> startingCatalogue() {
        return startingCatalogue;
    }

    List<Query> queries() {
        return Collections.unmodifiableList(queries);
    }

    /** Before each request, a change happens with probability rate / 1,000 (D9 clarification 13). */
    Iterator<Event> events(int requests) {
        return new Iterator<>() {
            int served = 0;
            Event pending = null;

            @Override
            public boolean hasNext() {
                return pending != null || served < requests;
            }

            @Override
            public Event next() {
                if (pending != null) {
                    Event e = pending;
                    pending = null;
                    return e;
                }
                served++;
                Event read = new Event.Read(queries.get(popularityRankToQuery[popularity.sample(trafficRnd)]));
                if (trafficRnd.nextInt(1000) < config.changesPer1000()) {
                    pending = read;
                    return nextChange();
                }
                return read;
            }
        };
    }

    /** The next product change, with the version it replaces. Remembering that version draws no random number. */
    Event.Write nextChange() {
        int w = changeRnd.nextInt(100);
        ChangeMix mix = config.mix();
        if (w < mix.insert || liveIds.isEmpty()) {
            Product p = newProduct(changeRnd);
            addLive(p);
            return new Event.Write(new Change.Upsert(++seq, p), null);
        }
        Product old = live.get(liveIds.get(changeRnd.nextInt(liveIds.size())));
        if (w < mix.insert + mix.delete) {
            removeLive(old.id());
            return new Event.Write(new Change.Delete(++seq, old.id()), old);
        }
        Product updated;
        if (w < mix.insert + mix.delete + mix.price) {
            updated = new Product(old.id(), old.termCounts(), old.vector(), model.changedPrice(changeRnd, old.priceCents()),
                    old.category());
        } else {
            int cluster = clusterOf.get(old.id());
            updated = new Product(old.id(), model.productText(changeRnd, cluster), model.vectorNear(changeRnd, cluster),
                    old.priceCents(), old.category());
        }
        live.put(updated.id(), updated);
        return new Event.Write(new Change.Upsert(++seq, updated), old);
    }

    private Product newProduct(Random rnd) {
        int cluster = rnd.nextInt(TextAndVectorModel.CLUSTERS);
        long id = freshId();
        clusterOf.put(id, cluster);
        return new Product(id, model.productText(rnd, cluster), model.vectorNear(rnd, cluster), model.price(rnd),
                rnd.nextInt(CATEGORIES));
    }

    private Query newQuery(Random rnd, int index, long[] sortedPrices) {
        int cluster = rnd.nextInt(TextAndVectorModel.CLUSTERS);
        int length = queryLength(rnd);
        Set<String> terms = new LinkedHashSet<>();
        while (terms.size() < length) {
            terms.add(model.token(rnd, cluster));
        }
        int vectorCluster = cluster;
        if (rnd.nextDouble() >= QUERY_SAME_CLUSTER) {
            vectorCluster = (cluster + 1 + rnd.nextInt(TextAndVectorModel.CLUSTERS - 1)) % TextAndVectorModel.CLUSTERS;
        }
        int category = rnd.nextDouble() < CATEGORY_FILTER_SHARE ? rnd.nextInt(CATEGORIES) : Filter.ANY_CATEGORY;
        long lo = Long.MIN_VALUE;
        long hi = Long.MAX_VALUE;
        if (rnd.nextDouble() < PRICE_FILTER_SHARE) {
            double width = 0.1 + 0.4 * rnd.nextDouble();
            double start = rnd.nextDouble() * (1 - width);
            int n = sortedPrices.length;
            lo = sortedPrices[(int) Math.floor(start * n)];
            hi = sortedPrices[Math.min(n - 1, (int) Math.ceil((start + width) * n) - 1)];
        }
        return new Query("q" + index, terms, model.vectorNear(rnd, vectorCluster), new Filter(category, lo, hi));
    }

    private static int queryLength(Random rnd) {
        double u = rnd.nextDouble();
        double cumulative = 0;
        for (int i = 0; i < QUERY_LENGTH_PROBABILITY.length; i++) {
            cumulative += QUERY_LENGTH_PROBABILITY[i];
            if (u < cumulative) {
                return i + 1;
            }
        }
        return QUERY_LENGTH_PROBABILITY.length;
    }

    /** Random IDs, so new products do not always lose score ties to older ones (D9 clarification 3). */
    private long freshId() {
        long id;
        do {
            id = 1 + (long) (idRnd.nextDouble() * MAX_ID);
        } while (!usedIds.add(id));
        return id;
    }

    private void addLive(Product p) {
        liveIndex.put(p.id(), liveIds.size());
        liveIds.add(p.id());
        live.put(p.id(), p);
    }

    private void removeLive(long id) {
        int index = liveIndex.remove(id);
        long last = liveIds.removeLast();
        if (last != id) {
            liveIds.set(index, last);
            liveIndex.put(last, index);
        }
        live.remove(id);
    }

    private static void shuffle(int[] a, Random rnd) {
        for (int i = a.length - 1; i > 0; i--) {
            int j = rnd.nextInt(i + 1);
            int tmp = a[i];
            a[i] = a[j];
            a[j] = tmp;
        }
    }

    static long subSeed(long seed, int stream) {
        long z = seed * 0x9E3779B97F4A7C15L + stream * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
