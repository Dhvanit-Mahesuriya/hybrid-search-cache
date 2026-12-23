package hybridcache.core;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** One cached query: two ranked lists, the fused top K, and the last change applied to it. */
public final class CacheEntry {
    private final Query query;
    private final Map<ListKind, RankedList> lists = new EnumMap<>(ListKind.class);
    private List<Long> topK = List.of();
    private boolean fusedIsCurrent = false;
    private long lastAppliedSeq;

    CacheEntry(Query query, long builtAtSeq) {
        this.query = query;
        this.lastAppliedSeq = builtAtSeq;
    }

    public Query query() {
        return query;
    }

    public RankedList list(ListKind kind) {
        return lists.get(kind);
    }

    public long lastAppliedSeq() {
        return lastAppliedSeq;
    }

    void setList(ListKind kind, RankedList list) {
        lists.put(kind, list);
        fusedIsCurrent = false;
    }

    void markChanged() {
        fusedIsCurrent = false;
    }

    void setLastAppliedSeq(long seq) {
        lastAppliedSeq = seq;
    }

    /** False if a list changed since the last read. Then {@link #topK()} may be out of date. */
    public boolean fusedIsCurrent() {
        return fusedIsCurrent;
    }

    /** The last fused result; it may be out of date until the next read. */
    public List<Long> topK() {
        return topK;
    }

    void setTopK(List<Long> fused) {
        topK = List.copyOf(fused);
        fusedIsCurrent = true;
    }
}
