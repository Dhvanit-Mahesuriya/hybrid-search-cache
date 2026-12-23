package hybridcache.sim;

import hybridcache.core.CacheEntry;
import hybridcache.core.ListKind;
import hybridcache.core.Query;

/**
 * Accounted bytes per cache entry (D9 "Memory"). A fixed, documented model rather than JVM measurement,
 * so every strategy is charged by the same rule and runs are reproducible.
 *
 * <p>Counted: entry overhead, query key, query terms, query vector, filter, stored results, ranked lists
 * (ID + score per entry, plus floor and flags), timestamps and sequence numbers.
 * The M2 matcher scans every entry and keeps no inverted index and no product-to-entry map,
 * so those cost 0 bytes here. If they are added (M6 ablation), they must be charged here.
 */
final class MemoryModel {
    static final int ENTRY_OVERHEAD = 48; // object header, map slot, LRU links
    static final int QUERY_KEY = 8;
    static final int TERM = 4; // term id
    static final int VECTOR_COMPONENT = 4; // float
    static final int FILTER = 20; // int category + two long prices
    static final int RESULT_ID = 8;
    static final int LIST_ENTRY = 16; // long id + double score
    static final int LIST_HEADER = 24; // floor (id + score) + exhausted/valid flags and size
    static final int TIMESTAMP = 8;
    static final int SEQ = 8;

    /** The query length used to size the "full repair entry" of the budget. */
    static final int BUDGET_QUERY_TERMS = 3;

    private MemoryModel() {
    }

    static long ttlEntry(int resultCount) {
        return ENTRY_OVERHEAD + QUERY_KEY + (long) RESULT_ID * resultCount + TIMESTAMP;
    }

    static long clearAllEntry(int resultCount) {
        return ENTRY_OVERHEAD + QUERY_KEY + (long) RESULT_ID * resultCount;
    }

    /** Entries that keep ranked lists (delete-affected and repair), as counted in D9. */
    static long listEntry(Query query, int resultCount, int textEntries, int vectorEntries) {
        return listEntry(query, resultCount, textEntries, vectorEntries, query.vector().length, LIST_ENTRY);
    }

    /**
     * D14: the same entry, but the stored query vector counts as {@code vectorDims} components, whatever the length
     * of the simulated one, and a list entry counts as {@code listEntryBytes}. A small entry has no list entries:
     * its two list headers hold the key at place L and the flag (D15).
     */
    static EntrySize counting(int vectorDims, int listEntryBytes) {
        return (query, resultCount, textEntries, vectorEntries) ->
                listEntry(query, resultCount, textEntries, vectorEntries, vectorDims, listEntryBytes);
    }

    private static long listEntry(Query query, int resultCount, int textEntries, int vectorEntries, int vectorDims,
                                  int listEntryBytes) {
        return ENTRY_OVERHEAD + QUERY_KEY
                + (long) TERM * query.terms().size()
                + (long) VECTOR_COMPONENT * vectorDims
                + FILTER
                + (long) RESULT_ID * resultCount
                + 2L * LIST_HEADER + (long) listEntryBytes * (textEntries + vectorEntries)
                + SEQ;
    }

    static long repairEntry(EntrySize size, CacheEntry entry, int resultCount) {
        return size.of(entry.query(), resultCount, entry.list(ListKind.TEXT).size(), entry.list(ListKind.VECTOR).size());
    }

    /** A repair entry with full lists (D entries each), K results, 3 terms and a 64-dim vector. */
    static long fullRepairEntry(int topK, int capacityD, int dim) {
        return ENTRY_OVERHEAD + QUERY_KEY + (long) TERM * BUDGET_QUERY_TERMS + (long) VECTOR_COMPONENT * dim + FILTER
                + (long) RESULT_ID * topK + 2L * LIST_HEADER + 2L * LIST_ENTRY * capacityD + SEQ;
    }
}
