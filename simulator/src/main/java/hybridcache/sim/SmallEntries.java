package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.Product;
import hybridcache.core.Scoring;

import java.util.ArrayList;
import java.util.List;

/** The small entries of one D14 strategy: rules 4 (eviction), 5 (product changes) and 6 (reads). */
final class SmallEntries {
    private final Scoring scoring;
    private final EntrySize entrySize;
    private final ByLastRead<SmallEntry> stored = new ByLastRead<>();

    SmallEntries(Scoring scoring, EntrySize entrySize) {
        this.scoring = scoring;
        this.entrySize = entrySize;
    }

    /** Rule 6: the stored answer, without a search. Null if the query has no small entry. */
    List<Long> read(String key, long now) {
        SmallEntry entry = stored.get(key);
        if (entry == null) {
            return null;
        }
        stored.markRead(key, now);
        return entry.topK();
    }

    void add(SmallEntry entry, long lastRead) {
        stored.put(entry.query().key(), entry, lastRead, entrySize.of(entry.query(), entry.topK().size(), 0, 0));
    }

    /** Rule 5: deletes every small entry that the change may affect. Returns the keys of the deleted entries. */
    List<String> deleteAffected(Change change, Product before) {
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
    String evictOldest() {
        String key = stored.oldest();
        stored.remove(key);
        return key;
    }

    long totalBytes() {
        return stored.totalBytes();
    }

    int size() {
        return stored.size();
    }
}
