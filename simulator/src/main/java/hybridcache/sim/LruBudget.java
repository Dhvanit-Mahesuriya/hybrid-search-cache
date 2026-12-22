package hybridcache.sim;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Tracks accounted bytes per key and evicts least recently used keys when the total exceeds the budget.
 * Recency changes only on {@link #touch}; resizing an entry after a product change does not count as use.
 */
final class LruBudget {
    private final long budgetBytes;
    private final LinkedHashSet<String> order = new LinkedHashSet<>(); // least recent first
    private final Map<String, Long> sizes = new HashMap<>();
    private long total = 0;

    LruBudget(long budgetBytes) {
        this.budgetBytes = budgetBytes;
    }

    /** Marks the key as most recently used. */
    void touch(String key) {
        if (order.remove(key)) {
            order.add(key);
        }
    }

    /** Adds a new key as most recently used, or changes an existing key's size without changing its recency. */
    void setSize(String key, long bytes) {
        Long old = sizes.put(key, bytes);
        if (old == null) {
            order.add(key);
            total += bytes;
        } else {
            total += bytes - old;
        }
    }

    void remove(String key) {
        Long old = sizes.remove(key);
        if (old != null) {
            order.remove(key);
            total -= old;
        }
    }

    void clear() {
        order.clear();
        sizes.clear();
        total = 0;
    }

    /**
     * Evicts least recently used keys until the total fits. {@code protect} (the entry just read) goes last,
     * and only if it alone exceeds the budget. Returns the evicted keys, oldest first.
     */
    List<String> evictToFit(String protect) {
        List<String> evicted = new ArrayList<>();
        Iterator<String> it = order.iterator();
        while (total > budgetBytes && it.hasNext()) {
            String key = it.next();
            if (!key.equals(protect)) {
                it.remove();
                total -= sizes.remove(key);
                evicted.add(key);
            }
        }
        if (total > budgetBytes && protect != null && sizes.containsKey(protect)) {
            remove(protect);
            evicted.add(protect);
        }
        return evicted;
    }

    long totalBytes() {
        return total;
    }

    int entries() {
        return sizes.size();
    }

    long budgetBytes() {
        return budgetBytes;
    }
}
