package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.Rrf;
import hybridcache.core.ScoredId;
import hybridcache.core.Scoring;
import hybridcache.core.SearchBackend;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Exact search over the simulated catalogue: an inverted index for text, a full scan for vectors.
 *
 * <p>All strategies run in lockstep on the same catalogue, so results are memoized per (query, list)
 * until the next change. A memoized result is a prefix-complete top {@code memoDepth}, so any smaller
 * limit is answered with its prefix. This changes no result; SimBackendTest checks it against brute force.
 * Strategies count their own calls (CountingBackend), so memo hits still count as backend searches.
 */
final class SimBackend implements SearchBackend {
    private final Scoring scoring;
    private final int memoDepth;
    // Products live in slots 0..size-1 of parallel arrays. A delete moves the last slot into the gap.
    // Flat arrays keep the vector scan in contiguous memory; the arithmetic is unchanged (see vectorScan).
    private final Map<Long, Integer> slotOf = new HashMap<>();
    private Product[] slotProduct = new Product[16];
    private int[] slotCategory = new int[16];
    private long[] slotPrice = new long[16];
    private int[] slotLength = new int[16];
    private int[] slotSeen = new int[16]; // text search: slot already scored in search number slotSeen[s]
    private int searchStamp = 0;
    private float[] slotVectors = new float[0];
    private int dim = -1; // vector length shared by every product, or -2 if they differ (no fast path)
    private int size = 0;
    private final Map<String, Set<Long>> postings = new HashMap<>();
    private final Map<ListKind, Map<String, Memo>> memo = new EnumMap<>(ListKind.class);
    private long seq = 0;
    private long computedSearches = 0; // full searches made to answer searches
    private long checkSearches = 0; // full searches made only to check kept lists

    SimBackend(Scoring scoring, Collection<Product> startingCatalogue, int memoDepth) {
        this.scoring = scoring;
        this.memoDepth = memoDepth;
        for (ListKind kind : ListKind.values()) {
            memo.put(kind, new HashMap<>());
        }
        for (Product p : startingCatalogue) {
            add(p);
        }
    }

    void apply(Change change) {
        applyToCatalogue(change);
        updateMemo(change);
    }

    /** Test hook: changes the catalogue but leaves every kept result as it was, so a check must catch it. */
    void applyLeavingMemoStaleForTest(Change change) {
        applyToCatalogue(change);
    }

    private void applyToCatalogue(Change change) {
        if (change.seq() <= seq) {
            throw new IllegalStateException("change " + change.seq() + " after " + seq);
        }
        switch (change) {
            case Change.Upsert u -> {
                removeIfPresent(u.product().id());
                add(u.product());
            }
            case Change.Delete d -> removeIfPresent(d.productId());
        }
        seq = change.seq();
    }

    /**
     * Drops a kept list only if the change can alter it (review of Stage A, item 1b):
     * the product was in the list and now no longer matches or has another score; or it was not in the list,
     * now matches, and either the list held every match or the product ranks above its last entry.
     * Any other change leaves the list's top {@code depth} exactly as a new search would return it.
     */
    private void updateMemo(Change change) {
        long id = switch (change) {
            case Change.Upsert u -> u.product().id();
            case Change.Delete d -> d.productId();
        };
        Product now = change instanceof Change.Upsert u ? u.product() : null;
        for (ListKind kind : ListKind.values()) {
            memo.get(kind).values().removeIf(m -> canAlter(m, kind, id, now));
        }
    }

    private boolean canAlter(Memo m, ListKind kind, long id, Product now) {
        ScoredId old = m.find(id);
        ScoredId fresh = null;
        if (now != null && m.query().filter().passes(now)) {
            OptionalDouble score = scoring.score(kind, m.query(), now);
            if (score.isPresent()) {
                fresh = new ScoredId(id, score.getAsDouble());
            }
        }
        if (old != null) {
            return !old.equals(fresh);
        }
        if (fresh == null) {
            return false;
        }
        return m.top().size() < m.depth() || !ranksAfter(fresh.score(), id, m.top().getLast());
    }

    /**
     * Every 100th read the simulation calls this (review item 1c): both kept lists of the query are compared
     * with a full search of the same depth. A difference means the memo rules are wrong; the run stops.
     */
    void checkAgainstFullSearch(Query query) {
        for (ListKind kind : ListKind.values()) {
            Memo m = memo.get(kind).get(query.key());
            if (m == null) {
                continue;
            }
            checkSearches++;
            List<ScoredId> full = compute(query, kind, m.depth());
            if (!full.equals(m.top())) {
                throw new IllegalStateException("kept " + kind + " list of " + query.key()
                        + " differs from a full search after change " + seq);
            }
        }
    }

    /** A result computed with limit {@code depth}: the first min(depth, matches) entries, exact. */
    private record Memo(Query query, int depth, List<ScoredId> top, long[] ids) {
        Memo(Query query, int depth, List<ScoredId> top) {
            this(query, depth, top, top.stream().mapToLong(ScoredId::productId).toArray());
        }

        ScoredId find(long id) {
            for (int i = 0; i < ids.length; i++) {
                if (ids[i] == id) {
                    return top.get(i);
                }
            }
            return null;
        }
    }

    @Override
    public List<ScoredId> search(Query query, ListKind kind, int limit) {
        Map<String, Memo> byQuery = memo.get(kind);
        Memo m = byQuery.get(query.key());
        if (m == null || m.depth() < limit) {
            int depth = Math.max(limit, memoDepth);
            computedSearches++;
            m = new Memo(query, depth, compute(query, kind, depth));
            byQuery.put(query.key(), m);
        }
        return m.top().size() <= limit ? m.top() : m.top().subList(0, limit);
    }

    /** Fresh top K after fusing the first L entries of each list. */
    List<Long> freshTopK(Query query, int depthL, int topK, int rrfK) {
        return Rrf.fuse(ids(search(query, ListKind.TEXT, depthL)), ids(search(query, ListKind.VECTOR, depthL)),
                depthL, topK, rrfK);
    }

    static List<Long> ids(List<ScoredId> list) {
        List<Long> ids = new ArrayList<>(list.size());
        for (ScoredId s : list) {
            ids.add(s.productId());
        }
        return ids;
    }

    private List<ScoredId> compute(Query query, ListKind kind, int limit) {
        if (kind == ListKind.VECTOR && scoring instanceof Bm25Scoring && dim >= 0 && query.vector().length == dim) {
            return vectorScan(query, limit);
        }
        if (kind == ListKind.TEXT && scoring instanceof Bm25Scoring bm25) {
            return textSearch(bm25, query, limit);
        }
        Collection<Product> candidates = kind == ListKind.TEXT ? textCandidates(query) : liveProducts();
        // Max-heap on rank order: the worst kept entry sits at the head and is dropped first. O(M log limit).
        PriorityQueue<ScoredId> best = new PriorityQueue<>(ScoredId.RANK_ORDER.reversed());
        for (Product p : candidates) {
            if (!query.filter().passes(p)) {
                continue;
            }
            OptionalDouble score = scoring.score(kind, query, p);
            if (score.isPresent()) {
                // Once the heap is full, a candidate that ranks after the worst kept entry would be added and
                // dropped at once. Skipping it keeps the same set: rank order is total (score, then unique ID).
                if (best.size() == limit && ranksAfter(score.getAsDouble(), p.id(), best.peek())) {
                    continue;
                }
                best.add(new ScoredId(p.id(), score.getAsDouble()));
                if (best.size() > limit) {
                    best.poll();
                }
            }
        }
        List<ScoredId> sorted = new ArrayList<>(best);
        sorted.sort(ScoredId.RANK_ORDER);
        return List.copyOf(sorted);
    }

    /**
     * The VECTOR search for Bm25Scoring over the flat arrays. Same filter test as Filter.passes and the same
     * sum as Bm25Scoring.dot (double products added in index order), so every score is bitwise identical.
     * SimBackendTest compares the results with the brute-force oracle, which calls Bm25Scoring itself.
     */
    private List<ScoredId> vectorScan(Query query, int limit) {
        Filter f = query.filter();
        float[] q = query.vector();
        PriorityQueue<ScoredId> best = new PriorityQueue<>(ScoredId.RANK_ORDER.reversed());
        int[] pass = new int[size];
        int n = 0;
        for (int s = 0; s < size; s++) {
            if ((f.category() == Filter.ANY_CATEGORY || f.category() == slotCategory[s])
                    && slotPrice[s] >= f.minPriceCents() && slotPrice[s] <= f.maxPriceCents()) {
                pass[n++] = s;
            }
        }
        // Four products at a time: four independent sums, each still added in index order, so the CPU can
        // overlap them without changing any result.
        int j = 0;
        for (; j + 4 <= n; j += 4) {
            int b0 = pass[j] * dim;
            int b1 = pass[j + 1] * dim;
            int b2 = pass[j + 2] * dim;
            int b3 = pass[j + 3] * dim;
            double s0 = 0;
            double s1 = 0;
            double s2 = 0;
            double s3 = 0;
            for (int i = 0; i < dim; i++) {
                double qi = q[i];
                s0 += qi * slotVectors[b0 + i];
                s1 += qi * slotVectors[b1 + i];
                s2 += qi * slotVectors[b2 + i];
                s3 += qi * slotVectors[b3 + i];
            }
            offer(best, limit, s0, slotProduct[pass[j]].id());
            offer(best, limit, s1, slotProduct[pass[j + 1]].id());
            offer(best, limit, s2, slotProduct[pass[j + 2]].id());
            offer(best, limit, s3, slotProduct[pass[j + 3]].id());
        }
        for (; j < n; j++) {
            int base = pass[j] * dim;
            double sum = 0;
            for (int i = 0; i < dim; i++) {
                sum += (double) q[i] * slotVectors[base + i];
            }
            offer(best, limit, sum, slotProduct[pass[j]].id());
        }
        List<ScoredId> sorted = new ArrayList<>(best);
        sorted.sort(ScoredId.RANK_ORDER);
        return List.copyOf(sorted);
    }

    /**
     * The TEXT search for Bm25Scoring: every product in a posting list of a query term, each scored once,
     * with the same filter test as Filter.passes and the same Bm25Scoring.textScore as the scoring interface.
     */
    private List<ScoredId> textSearch(Bm25Scoring bm25, Query query, int limit) {
        if (++searchStamp == Integer.MAX_VALUE) {
            Arrays.fill(slotSeen, 0);
            searchStamp = 1;
        }
        Filter f = query.filter();
        String[] terms = Bm25Scoring.sortedTerms(query);
        double[] idfs = bm25.idfs(terms);
        PriorityQueue<ScoredId> best = new PriorityQueue<>(ScoredId.RANK_ORDER.reversed());
        for (String term : terms) {
            for (long id : postings.getOrDefault(term, Set.of())) {
                int s = slotOf.get(id);
                if (slotSeen[s] == searchStamp) {
                    continue;
                }
                slotSeen[s] = searchStamp;
                if ((f.category() != Filter.ANY_CATEGORY && f.category() != slotCategory[s])
                        || slotPrice[s] < f.minPriceCents() || slotPrice[s] > f.maxPriceCents()) {
                    continue;
                }
                double score = bm25.textScore(terms, idfs, slotProduct[s].termCounts(), slotLength[s]);
                if (!Double.isNaN(score)) {
                    offer(best, limit, score, id);
                }
            }
        }
        List<ScoredId> sorted = new ArrayList<>(best);
        sorted.sort(ScoredId.RANK_ORDER);
        return List.copyOf(sorted);
    }

    private static void offer(PriorityQueue<ScoredId> best, int limit, double score, long id) {
        if (best.size() == limit && ranksAfter(score, id, best.peek())) {
            return;
        }
        best.add(new ScoredId(id, score));
        if (best.size() > limit) {
            best.poll();
        }
    }

    /** True if (score, id) ranks after {@code worst} in RANK_ORDER: lower score, or equal score and higher ID. */
    static boolean ranksAfter(double score, long id, ScoredId worst) {
        // Same as ScoredId.RANK_ORDER.compare(new ScoredId(id, score), worst) > 0, without the comparator chain.
        // ScoredId turns -0.0 into 0.0; adding 0.0 does the same here.
        int c = Double.compare(score + 0.0, worst.score());
        return c < 0 || (c == 0 && id > worst.productId());
    }

    private Collection<Product> textCandidates(Query query) {
        Set<Long> ids = new HashSet<>();
        for (String term : query.terms()) {
            ids.addAll(postings.getOrDefault(term, Set.of()));
        }
        List<Product> out = new ArrayList<>(ids.size());
        for (long id : ids) {
            out.add(slotProduct[slotOf.get(id)]);
        }
        return out;
    }

    private void add(Product p) {
        if (size == slotProduct.length) {
            int n = size * 2;
            slotProduct = Arrays.copyOf(slotProduct, n);
            slotCategory = Arrays.copyOf(slotCategory, n);
            slotPrice = Arrays.copyOf(slotPrice, n);
            slotLength = Arrays.copyOf(slotLength, n);
            slotSeen = Arrays.copyOf(slotSeen, n);
        }
        if (dim == -1) {
            dim = p.vector().length;
        } else if (dim != p.vector().length) {
            dim = -2;
        }
        if (dim >= 0) {
            if ((long) (size + 1) * dim > slotVectors.length) {
                slotVectors = Arrays.copyOf(slotVectors, Math.max(dim, slotVectors.length * 2));
            }
            System.arraycopy(p.vector(), 0, slotVectors, size * dim, dim);
        }
        slotProduct[size] = p;
        slotCategory[size] = p.category();
        slotPrice[size] = p.priceCents();
        slotLength[size] = p.length();
        slotSeen[size] = 0;
        slotOf.put(p.id(), size);
        size++;
        for (String term : p.terms()) {
            postings.computeIfAbsent(term, t -> new HashSet<>()).add(p.id());
        }
    }

    private void removeIfPresent(long id) {
        Integer slot = slotOf.remove(id);
        if (slot != null) {
            Product old = slotProduct[slot];
            int last = --size;
            if (slot != last) {
                slotProduct[slot] = slotProduct[last];
                slotCategory[slot] = slotCategory[last];
                slotPrice[slot] = slotPrice[last];
                slotLength[slot] = slotLength[last];
                slotSeen[slot] = slotSeen[last];
                if (dim >= 0) {
                    System.arraycopy(slotVectors, last * dim, slotVectors, slot * dim, dim);
                }
                slotOf.put(slotProduct[slot].id(), slot);
            }
            slotProduct[last] = null;
            for (String term : old.terms()) {
                postings.get(term).remove(id);
            }
        }
    }

    /** D9: the statistics stay frozen for the whole run. */
    @Override
    public long epoch() {
        return 0;
    }

    @Override
    public long seq() {
        return seq;
    }

    List<Product> liveProducts() {
        return Arrays.asList(slotProduct).subList(0, size);
    }

    long checkSearches() {
        return checkSearches;
    }

    long computedSearches() {
        return computedSearches;
    }
}
