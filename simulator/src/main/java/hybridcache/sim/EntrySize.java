package hybridcache.sim;

import hybridcache.core.Query;
import hybridcache.core.SmallEntry;

/** Accounted bytes of an entry that stores the query vector and two ranked lists. D9 and D14 count different sizes. */
@FunctionalInterface
interface EntrySize {
    long of(Query query, int resultCount, int textEntries, int vectorEntries);

    /** A small entry has no list entries. */
    default long ofSmall(SmallEntry entry) {
        return of(entry.query(), entry.topK().size(), 0, 0);
    }
}
