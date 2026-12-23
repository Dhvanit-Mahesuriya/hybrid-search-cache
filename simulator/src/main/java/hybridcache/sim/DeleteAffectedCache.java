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
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Strategy 4, the key baseline: the same matcher as repair, but no repair (D9).
 * Stores only the first L entries of each list. A change that alters the first L entries of a list
 * invalidates that list only; the next read searches that list again (cost 1).
 * A change that leaves the first L entries unchanged invalidates nothing.
 */
final class DeleteAffectedCache implements Strategy {
    private static final class StoredList {
        List<ScoredId> entries; // the first min(L, matches) entries, in rank order
        boolean holdsAllMatches; // fewer than L+1 matches existed when searched
        boolean valid;

        StoredList(List<ScoredId> searchResult, int depthL) {
            holdsAllMatches = searchResult.size() <= depthL;
            entries = new ArrayList<>(searchResult.subList(0, Math.min(depthL, searchResult.size())));
            valid = true;
        }

        Optional<ScoredId> find(long id) {
            return entries.stream().filter(e -> e.productId() == id).findFirst();
        }
    }

    private static final class Entry {
        final Query query;
        final Map<ListKind, StoredList> lists = new EnumMap<>(ListKind.class);
        List<Long> topK = List.of();
        boolean fused = false;

        Entry(Query query) {
            this.query = query;
        }
    }

    private final SimParams params;
    private final Scoring scoring;
    private final CountingBackend backend;
    private final LruBudget lru;
    private final EntrySize entrySize;
    private final Map<String, Entry> entries = new HashMap<>();
    private final Map<String, SearchCause> gone = new HashMap<>();
    private final long[] causes = new long[SearchCause.values().length];

    DeleteAffectedCache(SimParams params, Scoring scoring, SearchBackend backend, long budgetBytes) {
        this(params, scoring, backend, budgetBytes, MemoryModel::listEntry);
    }

    DeleteAffectedCache(SimParams params, Scoring scoring, SearchBackend backend, long budgetBytes, EntrySize entrySize) {
        this.params = params;
        this.scoring = scoring;
        this.backend = new CountingBackend(backend);
        this.lru = new LruBudget(budgetBytes);
        this.entrySize = entrySize;
    }

    @Override
    public String name() {
        return "delete-affected";
    }

    @Override
    public List<Long> read(Query query, long now) {
        Entry e = entries.get(query.key());
        SearchCause cause = SearchCause.INVALIDATED;
        if (e == null) {
            cause = gone.getOrDefault(query.key(), SearchCause.FIRST);
            e = new Entry(query);
            entries.put(query.key(), e);
        } else {
            lru.touch(query.key());
        }
        for (ListKind kind : ListKind.values()) {
            StoredList list = e.lists.get(kind);
            if (list == null || !list.valid) {
                causes[cause.ordinal()]++;
                e.lists.put(kind, new StoredList(backend.search(query, kind, params.depthL() + 1), params.depthL()));
                e.fused = false;
            }
        }
        if (!e.fused) {
            e.topK = Rrf.fuse(SimBackend.ids(e.lists.get(ListKind.TEXT).entries),
                    SimBackend.ids(e.lists.get(ListKind.VECTOR).entries), params.depthL(), params.topK(), params.rrfK());
            e.fused = true;
        }
        lru.setSize(query.key(), size(e));
        for (String key : lru.evictToFit(query.key())) {
            entries.remove(key);
            gone.put(key, SearchCause.EVICTED);
        }
        return e.topK;
    }

    @Override
    public void change(Change change, Product before) {
        for (Entry e : entries.values()) {
            boolean shrank = false;
            for (ListKind kind : ListKind.values()) {
                StoredList list = e.lists.get(kind);
                if (list.valid && changesFirstL(e.query, kind, list, change)) {
                    list.valid = false;
                    list.entries = List.of(); // an invalid list holds nothing until it is searched again
                    e.fused = false;
                    shrank = true;
                }
            }
            if (shrank) {
                lru.setSize(e.query.key(), size(e));
            }
        }
    }

    private boolean changesFirstL(Query query, ListKind kind, StoredList list, Change change) {
        return switch (change) {
            case Change.Delete d -> list.find(d.productId()).isPresent();
            case Change.Upsert u -> {
                Optional<ScoredId> old = list.find(u.product().id());
                Optional<ScoredId> now = scoreIfMatching(query, kind, u.product());
                if (old.equals(now)) {
                    yield false;
                }
                if (old.isPresent()) {
                    yield true; // it moved within, or left, the first L
                }
                if (now.isEmpty()) {
                    yield false;
                }
                if (list.entries.size() < params.depthL()) {
                    yield true; // the list held every match, so a new match joins the first L
                }
                yield ScoredId.RANK_ORDER.compare(now.get(), list.entries.getLast()) < 0;
            }
        };
    }

    private Optional<ScoredId> scoreIfMatching(Query query, ListKind kind, Product product) {
        if (!query.filter().passes(product)) {
            return Optional.empty();
        }
        OptionalDouble score = scoring.score(kind, query, product);
        return score.isPresent() ? Optional.of(new ScoredId(product.id(), score.getAsDouble())) : Optional.empty();
    }

    private long size(Entry e) {
        return entrySize.of(e.query, e.topK.size(),
                e.lists.get(ListKind.TEXT).entries.size(), e.lists.get(ListKind.VECTOR).entries.size());
    }

    @Override
    public long[] searchesByCause() {
        return causes.clone();
    }

    @Override
    public long listSearches() {
        return backend.listSearches();
    }

    @Override
    public long accountedBytes() {
        return lru.totalBytes();
    }

    @Override
    public int entries() {
        return entries.size();
    }
}
