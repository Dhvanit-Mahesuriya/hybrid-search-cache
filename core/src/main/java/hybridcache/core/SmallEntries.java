package hybridcache.core;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToLongFunction;

/** A set of small entries (D14): rules 4 (eviction), 5 (product changes) and 6 (reads). */
public final class SmallEntries {
    private final Scoring scoring;
    private final ToLongFunction<SmallEntry> bytesOf;
    private final ByLastRead<SmallEntry> stored = new ByLastRead<>();

    /** {@code bytesOf} says how many bytes an entry counts, so the memory model stays outside of core. */
    public SmallEntries(Scoring scoring, ToLongFunction<SmallEntry> bytesOf) {
        this.scoring = scoring;
        this.bytesOf = bytesOf;
    }

    /** Rule 6: the stored answer, without a search. Null if the query has no small entry. */
    public List<Long> read(String key, long now) {
        SmallEntry entry = stored.get(key);
        if (entry == null) {
            return null;
        }
        stored.markRead(key, now);
        return entry.topK();
    }

    public void add(SmallEntry entry, long lastRead) {
        stored.put(entry.query().key(), entry, lastRead, bytesOf.applyAsLong(entry));
    }

    /** Rule 5: deletes every small entry that the change may affect. Returns the keys of the deleted entries. */
    public List<String> deleteAffected(Change change, Product before) {
        Product after = change instanceof Change.Upsert u ? u.product() : null;
        List<String> deleted = new ArrayList<>();
        for (SmallEntry entry : stored.entries()) {
            if (entry.affectedBy(before, after, scoring)) {
                deleted.add(entry.query().key());
            }
        }
        deleted.forEach(stored::remove);
        return deleted;
    }

    /** Rule 4: evicts the small entry read longest ago. Returns its key. */
    public String evictOldest() {
        String key = stored.oldest();
        stored.remove(key);
        return key;
    }

    public long totalBytes() {
        return stored.totalBytes();
    }

    public int size() {
        return stored.size();
    }
}
