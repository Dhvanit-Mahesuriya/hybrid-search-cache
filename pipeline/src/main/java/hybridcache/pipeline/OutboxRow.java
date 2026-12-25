package hybridcache.pipeline;

import hybridcache.search.ShopProduct;

/**
 * One product change as the outbox stores it. {@code before} is null for an insert, {@code after} null for a delete. The
 * old version is exact, because it was read while holding the lock that every writer needs (D17).
 */
public record OutboxRow(long seq, long productId, ShopProduct before, ShopProduct after, long committedAtMicros) {
}
