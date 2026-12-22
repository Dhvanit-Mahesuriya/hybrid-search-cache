package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.Rrf;
import hybridcache.core.ScoredId;
import hybridcache.core.Scoring;
import hybridcache.core.SearchBackend;

import java.util.ArrayList;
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
    private final Map<Long, Product> products = new HashMap<>();
    private final Map<String, Set<Long>> postings = new HashMap<>();
    private final Map<ListKind, Map<String, Memo>> memo = new EnumMap<>(ListKind.class);
    private long seq = 0;
    private long computedSearches = 0;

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
        memo.values().forEach(Map::clear);
    }

    /** A result computed with limit {@code depth}: the first min(depth, matches) entries, exact. */
    private record Memo(int depth, List<ScoredId> top) {
    }

    @Override
    public List<ScoredId> search(Query query, ListKind kind, int limit) {
        Map<String, Memo> byQuery = memo.get(kind);
        Memo m = byQuery.get(query.key());
        if (m == null || m.depth() < limit) {
            int depth = Math.max(limit, memoDepth);
            m = new Memo(depth, compute(query, kind, depth));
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
        computedSearches++;
        Collection<Product> candidates = kind == ListKind.TEXT ? textCandidates(query) : products.values();
        // Max-heap on rank order: the worst kept entry sits at the head and is dropped first. O(M log limit).
        PriorityQueue<ScoredId> best = new PriorityQueue<>(ScoredId.RANK_ORDER.reversed());
        for (Product p : candidates) {
            if (!query.filter().passes(p)) {
                continue;
            }
            OptionalDouble score = scoring.score(kind, query, p);
            if (score.isPresent()) {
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

    private Collection<Product> textCandidates(Query query) {
        Set<Long> ids = new HashSet<>();
        for (String term : query.terms()) {
            ids.addAll(postings.getOrDefault(term, Set.of()));
        }
        List<Product> out = new ArrayList<>(ids.size());
        for (long id : ids) {
            out.add(products.get(id));
        }
        return out;
    }

    private void add(Product p) {
        products.put(p.id(), p);
        for (String term : p.terms()) {
            postings.computeIfAbsent(term, t -> new HashSet<>()).add(p.id());
        }
    }

    private void removeIfPresent(long id) {
        Product old = products.remove(id);
        if (old != null) {
            for (String term : old.terms()) {
                postings.get(term).remove(id);
            }
        }
    }

    @Override
    public long seq() {
        return seq;
    }

    Collection<Product> liveProducts() {
        return products.values();
    }

    long computedSearches() {
        return computedSearches;
    }
}
