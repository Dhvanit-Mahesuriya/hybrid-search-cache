package hybridcache.core;

/** One entry of the ordered change stream. {@code seq} increases by position in the stream. */
public sealed interface Change {
    long seq();

    /** Insert a new product or replace an existing one (an update is applied as one atomic delete + insert). */
    record Upsert(long seq, Product product) implements Change {
    }

    record Delete(long seq, long productId) implements Change {
    }
}
