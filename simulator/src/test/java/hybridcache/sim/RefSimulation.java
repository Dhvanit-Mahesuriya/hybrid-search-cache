package hybridcache.sim;

import hybridcache.check.BruteForceOracle;
import hybridcache.core.Change;
import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.ScoredId;
import hybridcache.core.Scoring;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;

/**
 * Independent reference simulator, used only to cross-check the real simulator.
 *
 * <p>Written from docs/DECISIONS.md (D9, D13 and "D13 details for an independent reimplementation") and
 * docs/CORRECTNESS.md only, without reading the strategy classes, SimBackend, Simulation, MemoryModel,
 * LruBudget or the core cache. Searches go through {@link BruteForceOracle}; fusion, the LRU budget,
 * the byte formulas and all five strategies are re-implemented here.
 *
 * <p>Choices where the documents are silent (each is also listed in the report that came with this file):
 * <ul>
 *   <li>Change {@code seq} values must strictly increase; otherwise this throws, because the documents
 *       do not say how a skipped duplicate should be counted.</li>
 *   <li>Every write event is one change for counting and for clear-all, even a delete of an unknown ID.</li>
 *   <li>A change is measured only once read number {@code W} has happened. With {@code W = 0}, measurement
 *       starts before the first event, so every change is measured (corrected D13).</li>
 *   <li>Repair and delete-affected fuse only during a read, so "the last fused result" in the byte formula
 *       is the result of the most recent read of that entry. A change re-measures list sizes but keeps that
 *       result count.</li>
 * </ul>
 */
final class RefSimulation {

    record RefCounts(String strategy, long budgetBytes, long reads, long staleReads, long hits,
                     long listSearches, long changes, long endEntries, long endBytes) {}

    /** D9 strategy 2: at least 3 values per factor of 10, from 1 to 100,000. */
    static final long[] TTL_SWEEP = {1, 2, 5, 10, 20, 50, 100, 200, 500, 1_000, 2_000, 5_000, 10_000, 20_000,
            50_000, 100_000};

    private RefSimulation() {
    }

    static List<RefCounts> run(List<Product> startingCatalogue, List<Event> events, Scoring scoring,
                               int topK, int depthL, int spareR, int rrfK, long[] budgetsBytes, long warmupReads) {
        if (topK < 1 || depthL < topK || spareR < 0 || rrfK < 0 || warmupReads < 0) {
            throw new IllegalArgumentException("bad settings: K=" + topK + " L=" + depthL + " R=" + spareR
                    + " rrfK=" + rrfK + " W=" + warmupReads);
        }
        Map<Long, Product> live = new HashMap<>();
        for (Product p : startingCatalogue) {
            if (live.put(p.id(), p) != null) {
                throw new IllegalArgumentException("duplicate product ID in starting catalogue: " + p.id());
            }
        }
        BruteForceOracle oracle = new BruteForceOracle(scoring);
        Settings s = new Settings(topK, depthL, depthL + spareR, rrfK);

        List<Strategy> strategies = new ArrayList<>();
        strategies.add(new NoCache(s));
        for (long budget : budgetsBytes) {
            for (long ttl : TTL_SWEEP) {
                strategies.add(new Ttl(s, budget, ttl));
            }
            strategies.add(new ClearAll(s, budget));
            strategies.add(new DeleteAffected(s, budget));
            strategies.add(new Repair(s, budget));
        }

        Searcher searcher = new Searcher(oracle, live.values());
        long readNo = 0;
        long measuredReads = 0;
        long measuredChanges = 0;
        long lastSeq = Long.MIN_VALUE;
        for (Event event : events) {
            switch (event) {
                case Event.Read r -> {
                    Query q = r.query();
                    boolean measured = readNo >= warmupReads;
                    searcher.startRead(q);
                    List<Long> fresh = measured ? oracle.freshTopK(live.values(), q, depthL, topK, rrfK) : null;
                    for (Strategy st : strategies) {
                        st.read(q, readNo, searcher, measured, fresh);
                    }
                    if (measured) {
                        measuredReads++;
                    }
                    readNo++;
                }
                case Event.Write w -> {
                    Change c = w.change();
                    if (c.seq() <= lastSeq) {
                        throw new IllegalArgumentException("change seq not increasing: " + c.seq() + " after " + lastSeq);
                    }
                    lastSeq = c.seq();
                    // Measurement starts at read W: changes before that read are not measured.
                    // With W = 0 it starts before the first event, so every change is measured (corrected D13).
                    boolean measured = warmupReads == 0 || readNo > warmupReads;
                    ChangeView view;
                    switch (c) {
                        case Change.Upsert u -> {
                            live.put(u.product().id(), u.product());
                            view = new ChangeView(scoring, u.product().id(), u.product());
                        }
                        case Change.Delete d -> {
                            live.remove(d.productId());
                            view = new ChangeView(scoring, d.productId(), null);
                        }
                    }
                    searcher.catalogueChanged();
                    for (Strategy st : strategies) {
                        st.change(view);
                    }
                    if (measured) {
                        measuredChanges++;
                    }
                }
            }
        }

        List<RefCounts> rows = new ArrayList<>();
        for (Strategy st : strategies) {
            rows.add(new RefCounts(st.name, st.budget, measuredReads, st.stale, st.hits, st.searches,
                    measuredChanges, st.endEntries(), st.endBytes()));
        }
        return rows;
    }

    // ---------------------------------------------------------------- settings, search, change

    private record Settings(int k, int l, int d, int rrfK) {
    }

    /** Fresh lists of the current read's query, computed once per read (the catalogue does not change during a read). */
    private static final class Searcher {
        private final BruteForceOracle oracle;
        private final Collection<Product> live;
        private Query query;
        private List<ScoredId> text;
        private List<ScoredId> vector;

        Searcher(BruteForceOracle oracle, Collection<Product> live) {
            this.oracle = oracle;
            this.live = live;
        }

        void startRead(Query q) {
            query = q;
            text = null;
            vector = null;
        }

        void catalogueChanged() {
            query = null;
            text = null;
            vector = null;
        }

        List<ScoredId> search(ListKind kind, int depth) {
            List<ScoredId> full;
            if (kind == ListKind.TEXT) {
                if (text == null) {
                    text = oracle.freshList(live, query, kind);
                }
                full = text;
            } else {
                if (vector == null) {
                    vector = oracle.freshList(live, query, kind);
                }
                full = vector;
            }
            return List.copyOf(full.subList(0, Math.min(depth, full.size())));
        }
    }

    /** One change as the strategies see it: the product ID and its new version (null when deleted). */
    private static final class ChangeView {
        private final Scoring scoring;
        final long id;
        private final Product after;
        private final Map<String, OptionalDouble[]> memo = new HashMap<>();

        ChangeView(Scoring scoring, long id, Product after) {
            this.scoring = scoring;
            this.id = id;
            this.after = after;
        }

        /** Score of the changed product in this list after the change; empty if it does not match (or is gone). */
        OptionalDouble score(Query q, ListKind kind) {
            if (after == null) {
                return OptionalDouble.empty();
            }
            OptionalDouble[] both = memo.computeIfAbsent(q.key(), k -> {
                OptionalDouble[] r = new OptionalDouble[2];
                boolean passes = q.filter().passes(after);
                r[0] = passes ? scoring.score(ListKind.TEXT, q, after) : OptionalDouble.empty();
                r[1] = passes ? scoring.score(ListKind.VECTOR, q, after) : OptionalDouble.empty();
                return r;
            });
            return both[kind == ListKind.TEXT ? 0 : 1];
        }
    }

    // ---------------------------------------------------------------- ordering and exact RRF

    /** Negative when a ranks before b: higher score first, then lower product ID. */
    static int rankCompare(ScoredId a, ScoredId b) {
        int byScore = Double.compare(b.score(), a.score());
        return byScore != 0 ? byScore : Long.compare(a.productId(), b.productId());
    }

    /**
     * Top K of RRF over the first L entries of each list. rrf = sum of 1 / (rrfK + rank), ranks from 1, kept as an
     * unreduced fraction num/den in long. Compared by exact cross-multiplication; ties by product ID ascending.
     */
    private static List<Long> fuse(List<ScoredId> text, List<ScoredId> vector, Settings s) {
        Map<Long, long[]> sums = new LinkedHashMap<>();
        for (List<ScoredId> list : List.of(text, vector)) {
            int n = Math.min(s.l(), list.size());
            for (int i = 0; i < n; i++) {
                long a = (long) s.rrfK() + i + 1;
                long[] f = sums.get(list.get(i).productId());
                if (f == null) {
                    sums.put(list.get(i).productId(), new long[]{1, a});
                } else {
                    // n/d + 1/a = (n*a + d) / (d*a)
                    long num = Math.addExact(Math.multiplyExact(f[0], a), f[1]);
                    long den = Math.multiplyExact(f[1], a);
                    f[0] = num;
                    f[1] = den;
                }
            }
        }
        List<Map.Entry<Long, long[]>> ranked = new ArrayList<>(sums.entrySet());
        ranked.sort((x, y) -> {
            long left = Math.multiplyExact(y.getValue()[0], x.getValue()[1]);
            long right = Math.multiplyExact(x.getValue()[0], y.getValue()[1]);
            int byValue = Long.compare(left, right);
            return byValue != 0 ? byValue : Long.compare(x.getKey(), y.getKey());
        });
        List<Long> top = new ArrayList<>();
        for (int i = 0; i < Math.min(s.k(), ranked.size()); i++) {
            top.add(ranked.get(i).getKey());
        }
        return List.copyOf(top);
    }

    // ---------------------------------------------------------------- memory (D13 constants)

    static long ttlEntryBytes(int resultIds) {
        return 48 + 8 + 8L * resultIds + 8;
    }

    static long clearAllEntryBytes(int resultIds) {
        return 48 + 8 + 8L * resultIds;
    }

    static long listEntryBytes(Query q, int resultIds, int textEntries, int vectorEntries) {
        return 48 + 8 + 4L * q.terms().size() + 4L * q.vector().length + 20 + 8L * resultIds + 2 * 24
                + 16L * (textEntries + vectorEntries) + 8;
    }

    // ---------------------------------------------------------------- LRU budget

    /** One byte budget with LRU order. Insertion order of the map is recency order: first = least recent. */
    private static final class Lru<E> {
        private static final class Slot<E> {
            final E value;
            long bytes;

            Slot(E value, long bytes) {
                this.value = value;
                this.bytes = bytes;
            }
        }

        private final LinkedHashMap<String, Slot<E>> map = new LinkedHashMap<>();
        private final long budget;
        private long total;

        Lru(long budget) {
            this.budget = budget;
        }

        E get(String key) {
            Slot<E> slot = map.get(key);
            return slot == null ? null : slot.value;
        }

        /** Makes the entry most recent and sets its size. */
        void touch(String key, long bytes) {
            Slot<E> slot = map.remove(key);
            map.put(key, slot);
            total += bytes - slot.bytes;
            slot.bytes = bytes;
        }

        /** Adds or replaces an entry as most recent. */
        void put(String key, E value, long bytes) {
            Slot<E> old = map.remove(key);
            if (old != null) {
                total -= old.bytes;
            }
            map.put(key, new Slot<>(value, bytes));
            total += bytes;
        }

        /** After a read: evict least recent entries other than {@code justRead}; evict it only if it alone exceeds. */
        void evictAfterRead(String justRead) {
            Iterator<Map.Entry<String, Slot<E>>> it = map.entrySet().iterator();
            while (total > budget && it.hasNext()) {
                Map.Entry<String, Slot<E>> e = it.next();
                if (e.getKey().equals(justRead)) {
                    continue;
                }
                total -= e.getValue().bytes;
                it.remove();
            }
            if (total > budget) {
                Slot<E> self = map.remove(justRead);
                if (self != null) {
                    total -= self.bytes;
                }
            }
        }

        /** After a change: apply it to every entry, re-measure every entry (recency kept), then evict until it fits. */
        void changeAll(Consumer<E> apply, ToLongFunction<E> measure) {
            for (Slot<E> slot : map.values()) {
                apply.accept(slot.value);
                long bytes = measure.applyAsLong(slot.value);
                total += bytes - slot.bytes;
                slot.bytes = bytes;
            }
            Iterator<Slot<E>> it = map.values().iterator();
            while (total > budget && it.hasNext()) {
                total -= it.next().bytes;
                it.remove();
            }
        }

        void clear() {
            map.clear();
            total = 0;
        }

        int size() {
            return map.size();
        }

        long total() {
            return total;
        }
    }

    // ---------------------------------------------------------------- strategies

    private abstract static class Strategy {
        final String name;
        final long budget;
        final Settings s;
        long stale;
        long hits;
        long searches;
        private long readSearches;

        Strategy(String name, long budget, Settings s) {
            this.name = name;
            this.budget = budget;
            this.s = s;
        }

        final void read(Query q, long now, Searcher searcher, boolean measured, List<Long> fresh) {
            readSearches = 0;
            List<Long> answer = answer(q, now, searcher);
            if (measured) {
                searches += readSearches;
                if (readSearches == 0) {
                    hits++;
                }
                if (!answer.equals(fresh)) {
                    stale++;
                }
            }
        }

        /** One list-search, counted against this strategy. */
        final List<ScoredId> search(Searcher searcher, ListKind kind, int depth) {
            readSearches++;
            return searcher.search(kind, depth);
        }

        abstract List<Long> answer(Query q, long now, Searcher searcher);

        abstract void change(ChangeView c);

        abstract long endEntries();

        abstract long endBytes();
    }

    private static final class NoCache extends Strategy {
        NoCache(Settings s) {
            super("no-cache", 0, s);
        }

        @Override
        List<Long> answer(Query q, long now, Searcher searcher) {
            return fuse(search(searcher, ListKind.TEXT, s.l()), search(searcher, ListKind.VECTOR, s.l()), s);
        }

        @Override
        void change(ChangeView c) {
        }

        @Override
        long endEntries() {
            return 0;
        }

        @Override
        long endBytes() {
            return 0;
        }
    }

    private record TtlEntry(long created, List<Long> result) {
    }

    private static final class Ttl extends Strategy {
        private final long ttl;
        private final Lru<TtlEntry> lru;

        Ttl(Settings s, long budget, long ttl) {
            super("ttl-" + ttl, budget, s);
            this.ttl = ttl;
            this.lru = new Lru<>(budget);
        }

        @Override
        List<Long> answer(Query q, long now, Searcher searcher) {
            TtlEntry e = lru.get(q.key());
            List<Long> result;
            if (e != null && now - e.created() < ttl) {
                result = e.result();
                lru.touch(q.key(), ttlEntryBytes(result.size()));
            } else {
                result = fuse(search(searcher, ListKind.TEXT, s.l()), search(searcher, ListKind.VECTOR, s.l()), s);
                lru.put(q.key(), new TtlEntry(now, result), ttlEntryBytes(result.size()));
            }
            lru.evictAfterRead(q.key());
            return result;
        }

        @Override
        void change(ChangeView c) {
            // TTL ignores changes.
        }

        @Override
        long endEntries() {
            return lru.size();
        }

        @Override
        long endBytes() {
            return lru.total();
        }
    }

    private static final class ClearAll extends Strategy {
        private final Lru<List<Long>> lru;

        ClearAll(Settings s, long budget) {
            super("clear-all", budget, s);
            this.lru = new Lru<>(budget);
        }

        @Override
        List<Long> answer(Query q, long now, Searcher searcher) {
            List<Long> result = lru.get(q.key());
            if (result != null) {
                lru.touch(q.key(), clearAllEntryBytes(result.size()));
            } else {
                result = fuse(search(searcher, ListKind.TEXT, s.l()), search(searcher, ListKind.VECTOR, s.l()), s);
                lru.put(q.key(), result, clearAllEntryBytes(result.size()));
            }
            lru.evictAfterRead(q.key());
            return result;
        }

        @Override
        void change(ChangeView c) {
            lru.clear();
        }

        @Override
        long endEntries() {
            return lru.size();
        }

        @Override
        long endBytes() {
            return lru.total();
        }
    }

    // ---- delete-affected

    /** One list of a delete-affected entry: the first min(L, matches) entries of a depth L + 1 search. */
    private static final class DaList {
        List<ScoredId> entries = List.of();
        boolean valid;
        /** The search returned at most L entries, so the list held every match. */
        boolean heldAll;
    }

    private static final class DaEntry {
        final Query q;
        final DaList text = new DaList();
        final DaList vector = new DaList();
        List<Long> result = List.of();

        DaEntry(Query q) {
            this.q = q;
        }

        DaList list(ListKind kind) {
            return kind == ListKind.TEXT ? text : vector;
        }
    }

    private static final class DeleteAffected extends Strategy {
        private final Lru<DaEntry> lru;

        DeleteAffected(Settings s, long budget) {
            super("delete-affected", budget, s);
            this.lru = new Lru<>(budget);
        }

        private long bytes(DaEntry e) {
            return listEntryBytes(e.q, e.result.size(), e.text.entries.size(), e.vector.entries.size());
        }

        private void fill(DaEntry e, ListKind kind, Searcher searcher) {
            List<ScoredId> found = search(searcher, kind, s.l() + 1);
            DaList list = e.list(kind);
            list.heldAll = found.size() <= s.l();
            list.entries = List.copyOf(found.subList(0, Math.min(s.l(), found.size())));
            list.valid = true;
        }

        @Override
        List<Long> answer(Query q, long now, Searcher searcher) {
            DaEntry e = lru.get(q.key());
            if (e == null) {
                e = new DaEntry(q);
                fill(e, ListKind.TEXT, searcher);
                fill(e, ListKind.VECTOR, searcher);
                e.result = fuse(e.text.entries, e.vector.entries, s);
                lru.put(q.key(), e, bytes(e));
            } else {
                boolean searched = false;
                for (ListKind kind : ListKind.values()) {
                    if (!e.list(kind).valid) {
                        fill(e, kind, searcher);
                        searched = true;
                    }
                }
                if (searched) {
                    e.result = fuse(e.text.entries, e.vector.entries, s);
                }
                lru.touch(q.key(), bytes(e));
            }
            List<Long> result = e.result;
            lru.evictAfterRead(q.key());
            return result;
        }

        @Override
        void change(ChangeView c) {
            lru.changeAll(e -> {
                for (ListKind kind : ListKind.values()) {
                    DaList list = e.list(kind);
                    if (list.valid && invalidates(list, c.score(e.q, kind), c.id, s.l())) {
                        list.valid = false;
                        list.heldAll = false;
                        list.entries = List.of();
                    }
                }
            }, this::bytes);
        }

        /**
         * D13: invalid if the product was in the first L entries with another score or no longer matches, or a new
         * match ranks above the L-th entry, or the list holds fewer than L entries (it held every match) and a new
         * match appears. A list holding exactly L entries is full: a new match ranking after its L-th entry leaves
         * the first L unchanged and invalidates nothing (corrected D13 wording).
         */
        private static boolean invalidates(DaList list, OptionalDouble newScore, long id, int depthL) {
            int at = indexOf(list.entries, id);
            if (at >= 0) {
                if (newScore.isEmpty()) {
                    return true;
                }
                double stored = list.entries.get(at).score();
                return Double.compare(stored, new ScoredId(id, newScore.getAsDouble()).score()) != 0;
            }
            if (newScore.isEmpty()) {
                return false;
            }
            if (list.heldAll && list.entries.size() < depthL) {
                return true;
            }
            ScoredId candidate = new ScoredId(id, newScore.getAsDouble());
            ScoredId last = list.entries.get(list.entries.size() - 1);
            return rankCompare(candidate, last) < 0;
        }

        @Override
        long endEntries() {
            return lru.size();
        }

        @Override
        long endBytes() {
            return lru.total();
        }
    }

    static int indexOf(List<ScoredId> entries, long id) {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).productId() == id) {
                return i;
            }
        }
        return -1;
    }

    // ---- repair (CORRECTNESS.md rules, lazy refill)

    /** I1: holds exactly the matches at or above floor in rank order; if exhausted, every match. I2: at most D. */
    private static final class RList {
        final ArrayList<ScoredId> entries = new ArrayList<>();
        ScoredId floor;
        boolean exhausted;

        /** Build / refill: search D + 1; keep all and mark exhausted if at most D came back, else keep D. */
        void build(List<ScoredId> found, int d) {
            entries.clear();
            if (found.size() <= d) {
                entries.addAll(found);
                exhausted = true;
                floor = null;
            } else {
                entries.addAll(found.subList(0, d));
                exhausted = false;
                floor = entries.get(d - 1);
            }
        }

        /** Delete: remove the product; floor does not move. */
        void remove(long id) {
            int at = indexOf(entries, id);
            if (at >= 0) {
                entries.remove(at);
            }
        }

        /** Insert: add a match if exhausted or at or above floor; on overflow drop the last and raise floor. */
        void offer(ScoredId s, int d) {
            if (!exhausted && rankCompare(s, floor) > 0) {
                return;
            }
            int pos = 0;
            while (pos < entries.size() && rankCompare(entries.get(pos), s) < 0) {
                pos++;
            }
            entries.add(pos, s);
            if (entries.size() > d) {
                entries.remove(entries.size() - 1);
                floor = entries.get(entries.size() - 1);
                exhausted = false;
            }
        }
    }

    private static final class RepEntry {
        final Query q;
        final RList text = new RList();
        final RList vector = new RList();
        List<Long> result = List.of();

        RepEntry(Query q) {
            this.q = q;
        }

        RList list(ListKind kind) {
            return kind == ListKind.TEXT ? text : vector;
        }
    }

    private static final class Repair extends Strategy {
        private final Lru<RepEntry> lru;

        Repair(Settings s, long budget) {
            super("repair", budget, s);
            this.lru = new Lru<>(budget);
        }

        private long bytes(RepEntry e) {
            return listEntryBytes(e.q, e.result.size(), e.text.entries.size(), e.vector.entries.size());
        }

        private void build(RepEntry e, ListKind kind, Searcher searcher) {
            e.list(kind).build(search(searcher, kind, s.d() + 1), s.d());
        }

        @Override
        List<Long> answer(Query q, long now, Searcher searcher) {
            RepEntry e = lru.get(q.key());
            if (e == null) {
                e = new RepEntry(q);
                build(e, ListKind.TEXT, searcher);
                build(e, ListKind.VECTOR, searcher);
                e.result = fuse(e.text.entries, e.vector.entries, s);
                lru.put(q.key(), e, bytes(e));
            } else {
                // Lazy refill: a list shorter than L that is not exhausted is rebuilt on read, alone.
                for (ListKind kind : ListKind.values()) {
                    RList list = e.list(kind);
                    if (list.entries.size() < s.l() && !list.exhausted) {
                        build(e, kind, searcher);
                    }
                }
                e.result = fuse(e.text.entries, e.vector.entries, s);
                lru.touch(q.key(), bytes(e));
            }
            List<Long> result = e.result;
            lru.evictAfterRead(q.key());
            return result;
        }

        @Override
        void change(ChangeView c) {
            lru.changeAll(e -> {
                for (ListKind kind : ListKind.values()) {
                    RList list = e.list(kind);
                    // An update is one delete + insert; a delete is only the first half.
                    list.remove(c.id);
                    OptionalDouble score = c.score(e.q, kind);
                    if (score.isPresent()) {
                        list.offer(new ScoredId(c.id, score.getAsDouble()), s.d());
                    }
                }
            }, this::bytes);
        }

        @Override
        long endEntries() {
            return lru.size();
        }

        @Override
        long endBytes() {
            return lru.total();
        }
    }
}
