package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.Rrf;
import hybridcache.core.ScoredId;
import hybridcache.core.Scoring;
import hybridcache.core.SearchBackend;
import hybridcache.search.EsciTraffic;
import hybridcache.search.LuceneCatalog;
import hybridcache.search.TextAnalysis;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

/**
 * The exact helper of D19: the real Lucene index, with the fresh lists of every query kept until a change could alter
 * them. It is the rule of {@link SimBackend} (and of delete-affected) without a memory limit, on Lucene instead of the
 * simulated catalogue. Every strategy gets its lists from here and counts its own searches, as in the simulator.
 *
 * <p>If this rule were wrong, every number of M6 would be wrong. So {@link #checkAgainstFullSearch} compares the kept
 * lists with a full Lucene search; the run calls it at every read of the first 2,000 measured reads and at every 100th
 * read, and one difference stops the run.
 */
final class LuceneExact implements Fresh, SearchBackend {
    private final LuceneCatalog catalog;
    private final TextAnalysis analysis;
    private final Scoring scoring;
    private final int memoDepth;
    private final int depthL;
    private final Map<ListKind, Map<String, Memo>> memo = new EnumMap<>(ListKind.class);
    private long memoEpoch;
    private long computedSearches = 0; // full searches made to answer searches
    private long checkSearches = 0; // full searches made only to check kept lists
    private long checkedReads = 0;

    LuceneExact(LuceneCatalog catalog, TextAnalysis analysis, int memoDepth, int depthL) {
        if (memoDepth < depthL) {
            throw new IllegalArgumentException("the kept lists must be at least L long, to tell short lists");
        }
        this.catalog = catalog;
        this.analysis = analysis;
        this.scoring = catalog.scoring();
        this.memoDepth = memoDepth;
        this.depthL = depthL;
        for (ListKind kind : ListKind.values()) {
            memo.put(kind, new HashMap<>());
        }
        this.memoEpoch = catalog.epoch();
    }

    /** Applies one change to the index and to the kept lists, and returns it as the strategies see it. */
    Change apply(EsciTraffic.Write w) {
        long seq = catalog.seq() + 1;
        Change change;
        if (w.after() == null) {
            catalog.delete(seq, w.productId());
            change = new Change.Delete(seq, w.productId());
        } else {
            catalog.upsert(seq, w.after());
            change = new Change.Upsert(seq, w.after().analyzed(analysis));
        }
        updateMemo(change);
        return change;
    }

    /** Test hook: changes the index but leaves every kept list as it was, so a check must catch it. */
    void applyLeavingMemoStaleForTest(EsciTraffic.Write w) {
        long seq = catalog.seq() + 1;
        if (w.after() == null) {
            catalog.delete(seq, w.productId());
        } else {
            catalog.upsert(seq, w.after());
        }
    }

    private void updateMemo(Change change) {
        if (catalog.epoch() != memoEpoch) { // a new epoch changes every score: nothing kept is valid (D16)
            memo.values().forEach(Map::clear);
            memoEpoch = catalog.epoch();
            return;
        }
        long id = switch (change) {
            case Change.Upsert u -> u.product().id();
            case Change.Delete d -> d.productId();
        };
        Product now = change instanceof Change.Upsert u ? u.product() : null;
        for (ListKind kind : ListKind.values()) {
            memo.get(kind).values().removeIf(m -> canAlter(m, kind, id, now));
        }
    }

    /**
     * As in SimBackend: the product was in the list and now no longer matches or has another score; or it was not in
     * the list, now matches, and either the list held every match or the product ranks above its last entry.
     */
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
        return m.top().size() < m.depth() || !SimBackend.ranksAfter(fresh.score(), id, m.top().getLast());
    }

    @Override
    public List<ScoredId> search(Query query, ListKind kind, int limit) {
        Map<String, Memo> byQuery = memo.get(kind);
        Memo m = byQuery.get(query.key());
        if (m == null || m.depth() < limit) {
            int depth = Math.max(limit, memoDepth);
            computedSearches++;
            m = new Memo(query, depth, catalog.search(query, kind, depth));
            byQuery.put(query.key(), m);
        }
        return m.top().size() <= limit ? m.top() : m.top().subList(0, limit);
    }

    @Override
    public List<Long> freshTopK(Query query, int depthL, int topK, int rrfK) {
        return Rrf.fuse(SimBackend.ids(search(query, ListKind.TEXT, depthL)), SimBackend.ids(search(query, ListKind.VECTOR, depthL)),
                depthL, topK, rrfK);
    }

    /** Both kept lists of the query against a full Lucene search of the same depth, every score bit for bit. */
    @Override
    public void checkAgainstFullSearch(Query query) {
        checkedReads++;
        for (ListKind kind : ListKind.values()) {
            Memo m = memo.get(kind).get(query.key());
            if (m == null) {
                throw new IllegalStateException("no kept " + kind + " list of " + query.key() + " to check");
            }
            checkSearches++;
            List<ScoredId> full = catalog.search(query, kind, m.depth());
            if (!same(full, m.top())) {
                throw new HelperDifference("kept " + kind + " list of " + query.key() + " differs from a full search after change "
                        + catalog.seq());
            }
        }
    }

    /** Equal IDs in the same order, and scores equal in every bit. */
    static boolean same(List<ScoredId> a, List<ScoredId> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i).productId() != b.get(i).productId()
                    || Double.doubleToRawLongBits(a.get(i).score()) != Double.doubleToRawLongBits(b.get(i).score())) {
                return false;
            }
        }
        return true;
    }

    /** Short (D19, section 2): the text or the vector list, with the filter, has fewer than L matches. */
    @Override
    public boolean isShort(Query query) {
        return search(query, ListKind.TEXT, depthL).size() < depthL || search(query, ListKind.VECTOR, depthL).size() < depthL;
    }

    @Override
    public long seq() {
        return catalog.seq();
    }

    @Override
    public long epoch() {
        return catalog.epoch();
    }

    long computedSearches() {
        return computedSearches;
    }

    long checkSearches() {
        return checkSearches;
    }

    long checkedReads() {
        return checkedReads;
    }

    /** A result computed with limit {@code depth}: the first min(depth, matches) entries, exact. */
    private record Memo(Query query, int depth, List<ScoredId> top, long[] ids) {
        Memo(Query query, int depth, List<ScoredId> top) {
            this(query, depth, List.copyOf(top), top.stream().mapToLong(ScoredId::productId).toArray());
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
}
