package hybridcache.server;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What a simple TTL cache would answer, shown beside the exact cache in the Rank Lab (D20, section 2). It is never used
 * to answer a search, it never touches the pipeline's cache, and it never searches: on a miss it keeps the fresh answer
 * that explain has already made. Its clock is its own count of answers; an entry made at answer t serves answers t to
 * t + TTL - 1, as the TTL caches of the simulator (D9).
 */
final class TtlPanel {
    /** D20: fixed, a value of D9's sweep. A person rarely makes 10,000 searches, so after a change it stays stale. */
    static final long TTL = 10_000;

    /** The TTL answer for one explain call. {@code age}: answers since it was kept; 0 means it was kept now. */
    record Shown(List<Long> ids, long age, boolean fromTtlCache, boolean stale) {
    }

    private record Entry(List<Long> ids, long keptAt) {
    }

    private final long ttl;
    private final Map<String, Entry> entries = new HashMap<>(); // at most one per query: only the known queries are searched
    private long now;
    private long answers;
    private long staleAnswers;

    TtlPanel() {
        this(TTL);
    }

    TtlPanel(long ttl) {
        if (ttl < 1) {
            throw new IllegalArgumentException("ttl must be >= 1: " + ttl);
        }
        this.ttl = ttl;
    }

    synchronized Shown answer(String key, List<Long> fresh) {
        long t = now++;
        Entry e = entries.get(key);
        boolean hit = e != null && t - e.keptAt() < ttl;
        if (!hit) {
            e = new Entry(List.copyOf(fresh), t);
            entries.put(key, e);
        }
        boolean stale = !e.ids().equals(fresh);
        answers++;
        if (stale) {
            staleAnswers++;
        }
        return new Shown(e.ids(), t - e.keptAt(), hit, stale);
    }

    synchronized long answers() {
        return answers;
    }

    synchronized long staleAnswers() {
        return staleAnswers;
    }

    long ttl() {
        return ttl;
    }
}
