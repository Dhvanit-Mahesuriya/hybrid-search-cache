package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.Query;

import java.util.List;

/** A caching strategy under test. The simulation applies each change to the backend before calling {@link #change}. */
interface Strategy {
    String name();

    /** Top K for the query at logical time {@code now} (the request number). */
    List<Long> read(Query query, long now);

    void change(Change change);

    /** List-searches this strategy has sent to the backend so far (a miss costs 2, a refill 1). */
    long listSearches();

    long accountedBytes();

    /** List-searches so far, split by cause, indexed by SearchCause.ordinal(). The parts sum to listSearches(). */
    long[] searchesByCause();

    int entries();
}
