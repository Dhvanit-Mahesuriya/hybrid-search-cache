package hybridcache.core;

import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;

/**
 * Entries with their size and the number of their last read (D15 "One order"). Full and small entries of D14 share
 * one numbering, so an entry that shrinks keeps its place in the order. A new size does not change the order.
 */
public final class ByLastRead<E> {
    private static final class Slot<E> {
        final String key;
        final E entry;
        long lastRead;
        long bytes;

        Slot(String key, E entry, long lastRead, long bytes) {
            this.key = key;
            this.entry = entry;
            this.lastRead = lastRead;
            this.bytes = bytes;
        }
    }

    private final Map<String, Slot<E>> slots = new HashMap<>();
    private final Map<String, E> entries = new HashMap<>();
    private final TreeSet<Slot<E>> oldestFirst = new TreeSet<>(
            Comparator.<Slot<E>>comparingLong(s -> s.lastRead).thenComparing(s -> s.key));
    private long totalBytes = 0;

    /** Adds an entry, or replaces the one stored under this key. */
    public void put(String key, E entry, long lastRead, long bytes) {
        remove(key);
        Slot<E> slot = new Slot<>(key, entry, lastRead, bytes);
        slots.put(key, slot);
        entries.put(key, entry);
        oldestFirst.add(slot);
        totalBytes += bytes;
    }

    /** The entry stored under this key, or null. Asking for it is not a read. */
    public E get(String key) {
        return entries.get(key);
    }

    public void markRead(String key, long now) {
        Slot<E> slot = slots.get(key);
        oldestFirst.remove(slot); // before its number changes, or the tree would not find it
        slot.lastRead = now;
        oldestFirst.add(slot);
    }

    public void resize(String key, long bytes) {
        Slot<E> slot = slots.get(key);
        totalBytes += bytes - slot.bytes;
        slot.bytes = bytes;
    }

    public void remove(String key) {
        Slot<E> slot = slots.remove(key);
        if (slot != null) {
            entries.remove(key);
            oldestFirst.remove(slot);
            totalBytes -= slot.bytes;
        }
    }

    /** The key of the entry read longest ago. */
    public String oldest() {
        return oldestFirst.first().key;
    }

    public long lastRead(String key) {
        return slots.get(key).lastRead;
    }

    public Collection<E> entries() {
        return Collections.unmodifiableCollection(entries.values());
    }

    public long totalBytes() {
        return totalBytes;
    }

    public int size() {
        return entries.size();
    }
}
