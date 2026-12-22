package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.Query;

/** One step of simulated traffic: a user request or a product change. */
sealed interface Event {
    record Read(Query query) implements Event {
    }

    record Write(Change change) implements Event {
    }
}
