package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.Product;
import hybridcache.core.Query;

/** One step of simulated traffic: a user request or a product change. */
sealed interface Event {
    record Read(Query query) implements Event {
    }

    /**
     * A product change. {@code before} is the product's live version just before it, or null if there was none.
     * Only the small entries of D14 use it (rule 5).
     */
    record Write(Change change, Product before) implements Event {
    }
}
