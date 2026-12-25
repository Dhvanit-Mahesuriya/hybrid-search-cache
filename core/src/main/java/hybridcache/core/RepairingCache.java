package hybridcache.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * A result cache that repairs its entries when products change.
 *
 * <p>For one statistics epoch only: this design was not chosen (D9, D14), so it knows no epochs.
 *
 * <p>Single-threaded in M1. The caller applies each change to the backend first, then to the cache.
 *
 * <p>Costs, with E cached entries and D = L + R:
 * apply is O(E * D) (every entry is checked; an inverted index comes later),
 * a hit is O(1) or O(L log L) after a change, a miss or refill is one backend search per list.
 */
public final class RepairingCache {
    private final CacheConfig config;
    private final SearchBackend backend;
    private final Scoring scoring;
    private final Map<String, CacheEntry> entries = new LinkedHashMap<>();
    private long hits;
    private long misses;
    private long listSearches;
    private long refills;

    public RepairingCache(CacheConfig config, SearchBackend backend, Scoring scoring) {
        this.config = config;
        this.backend = backend;
        this.scoring = scoring;
    }

    /** Returns the top K product IDs for the query, searching only on a miss or a pending refill. */
    public List<Long> get(Query query) {
        CacheEntry entry = entries.get(query.key());
        if (entry == null) {
            misses++;
            entry = new CacheEntry(query, backend.seq());
            for (ListKind kind : ListKind.values()) {
                entry.setList(kind, search(query, kind));
            }
            entries.put(query.key(), entry);
        } else {
            hits++;
            refillShortLists(entry);
        }
        if (!entry.fusedIsCurrent()) {
            entry.setTopK(Rrf.fuse(entry.list(ListKind.TEXT).ids(), entry.list(ListKind.VECTOR).ids(),
                    config.depthL(), config.topK(), config.rrfK()));
        }
        return entry.topK();
    }

    /**
     * Applies one change to every cached entry. A change already applied to an entry is skipped.
     * Returns the entries whose lists changed (repaired, or refilled under EAGER), so a caller can re-measure
     * only those.
     */
    public List<CacheEntry> apply(Change change) {
        List<CacheEntry> changedEntries = new ArrayList<>();
        for (CacheEntry entry : entries.values()) {
            if (change.seq() <= entry.lastAppliedSeq()) {
                continue;
            }
            boolean changed = false;
            for (ListKind kind : ListKind.values()) {
                changed |= repair(entry, kind, change);
            }
            entry.setLastAppliedSeq(change.seq());
            if (changed) {
                entry.markChanged();
            }
            // Checked only after the whole change, so an update (delete + insert) never refills in between.
            if (config.refillPolicy() == RefillPolicy.EAGER) {
                changed |= refillShortLists(entry);
            }
            if (changed) {
                changedEntries.add(entry);
            }
        }
        return changedEntries;
    }

    /** Returns true if the list's entries changed. */
    private boolean repair(CacheEntry entry, ListKind kind, Change change) {
        RankedList list = entry.list(kind);
        return switch (change) {
            case Change.Delete d -> list.remove(d.productId());
            case Change.Upsert u -> {
                Optional<ScoredId> old = list.find(u.product().id());
                Optional<ScoredId> now = scoreIfMatching(entry.query(), kind, u.product());
                if (old.equals(now)) {
                    yield false; // e.g. a price change that keeps filter membership
                }
                boolean removed = list.remove(u.product().id());
                boolean added = now.isPresent() && list.offer(now.get(), config.capacityD());
                yield removed || added;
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

    /** Returns true if a list was refilled. */
    private boolean refillShortLists(CacheEntry entry) {
        boolean refilled = false;
        for (ListKind kind : ListKind.values()) {
            if (entry.list(kind).needsRefill(config.depthL())) {
                refills++;
                entry.setList(kind, search(entry.query(), kind));
                refilled = true;
            }
        }
        return refilled;
    }

    private RankedList search(Query query, ListKind kind) {
        listSearches++;
        return RankedList.build(backend.search(query, kind, config.capacityD() + 1), config.capacityD());
    }

    /** Drops a cached entry, for example when an LRU budget evicts it. Returns true if it existed. */
    public boolean remove(String queryKey) {
        return entries.remove(queryKey) != null;
    }

    public Optional<CacheEntry> entry(Query query) {
        return Optional.ofNullable(entries.get(query.key()));
    }

    public Collection<CacheEntry> entries() {
        return Collections.unmodifiableCollection(entries.values());
    }

    public CacheStats stats() {
        return new CacheStats(hits, misses, listSearches, refills);
    }
}
