package hybridcache.sim;

import hybridcache.check.TableScoring;
import hybridcache.core.Change;
import hybridcache.core.Filter;
import hybridcache.core.Product;
import hybridcache.core.Query;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** A tiny hand-written catalogue with fixed scores, for tests whose numbers are checked by hand. */
final class ScriptedWorld {
    final TableScoring scoring = new TableScoring();
    final List<Product> start = new ArrayList<>();
    final List<Event> events = new ArrayList<>();
    long seq = 0;

    static Product product(long id) {
        return new Product(id, Set.of("x"), new float[0], 100, 0);
    }

    static Query query(String key) {
        return new Query(key, Set.of("x"), new float[0], Filter.ANY);
    }

    ScriptedWorld add(long id, Double text, double vector) {
        scoring.set(id, text, vector);
        start.add(product(id));
        return this;
    }

    ScriptedWorld read(Query q) {
        events.add(new Event.Read(q));
        return this;
    }

    ScriptedWorld delete(long id) {
        events.add(new Event.Write(new Change.Delete(++seq, id), product(id)));
        return this;
    }

    /** Inserts a new product; its scores must already be in the table. */
    ScriptedWorld insert(long id, Double text, double vector) {
        scoring.set(id, text, vector);
        events.add(new Event.Write(new Change.Upsert(++seq, product(id)), null));
        return this;
    }

    SimBackend backend(SimParams params) {
        return new SimBackend(scoring, start, params.capacityD() + 1);
    }
}
