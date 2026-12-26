package hybridcache.sim;

import hybridcache.core.Query;
import java.util.List;

/** What M6Simulation needs from an exact backend: the fresh answer, the check, and whether a query is short (D19). */
interface Fresh {
    List<Long> freshTopK(Query query, int depthL, int topK, int rrfK);

    /** Compares the kept lists of the query with a full search; throws {@link HelperDifference} if they differ. */
    void checkAgainstFullSearch(Query query);

    boolean isShort(Query query);
}
