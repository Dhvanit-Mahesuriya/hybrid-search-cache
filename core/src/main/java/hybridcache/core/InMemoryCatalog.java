package hybridcache.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.OptionalDouble;
import java.util.TreeMap;

/**
 * Exact search by scanning every product: O(N log N) per search.
 * The backend for M1 and the M2 simulator; Lucene replaces it in M3.
 */
public final class InMemoryCatalog implements SearchBackend {
    private final Scoring scoring;
    private final TreeMap<Long, Product> products = new TreeMap<>();
    private long seq = 0;

    public InMemoryCatalog(Scoring scoring) {
        this.scoring = scoring;
    }

    public void apply(Change change) {
        if (change.seq() <= seq) {
            return;
        }
        switch (change) {
            case Change.Upsert u -> products.put(u.product().id(), u.product());
            case Change.Delete d -> products.remove(d.productId());
        }
        seq = change.seq();
    }

    @Override
    public List<ScoredId> search(Query query, ListKind kind, int limit) {
        List<ScoredId> matches = new ArrayList<>();
        for (Product p : products.values()) {
            if (!query.filter().passes(p)) {
                continue;
            }
            OptionalDouble score = scoring.score(kind, query, p);
            if (score.isPresent()) {
                matches.add(new ScoredId(p.id(), score.getAsDouble()));
            }
        }
        matches.sort(ScoredId.RANK_ORDER);
        return matches.size() <= limit ? matches : List.copyOf(matches.subList(0, limit));
    }

    @Override
    public long seq() {
        return seq;
    }

    @Override
    public long epoch() {
        return 0;
    }

    /** Live products in product ID order. */
    public Collection<Product> liveProducts() {
        return Collections.unmodifiableCollection(products.values());
    }
}
